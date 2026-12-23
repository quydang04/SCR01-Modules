#define _GNU_SOURCE
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/netfilter.h>
#include <linux/netfilter/nfnetlink.h>
#include <linux/netfilter/nfnetlink_queue.h>
#include <linux/netlink.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <unistd.h>

#ifndef NETLINK_NO_ENOBUFS
#define NETLINK_NO_ENOBUFS 5
#endif

static volatile sig_atomic_t g_running = 1;
static const char *g_pidfile = NULL;

static void handle_signal(int sig) {
    (void)sig;
    g_running = 0;
}

static size_t align4(size_t len) {
    return (len + 3u) & ~3u;
}

static void log_err(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fflush(stderr);
}

static void report_startup_result(int sync_fd, const char *msg) {
    if (sync_fd < 0) return;
    size_t len = strlen(msg);
    size_t off = 0;
    while (off < len) {
        ssize_t w = write(sync_fd, msg + off, len - off);
        if (w < 0) {
            if (errno == EINTR) continue;
            break;
        }
        off += (size_t)w;
    }
    close(sync_fd);
}

static struct nlattr *nla_put_bytes(uint8_t *buf, size_t *offset, size_t cap,
                                    uint16_t type, const void *data, size_t data_len) {
    size_t total = NLA_HDRLEN + data_len;
    if (total > 0xFFFFu) {
        return NULL;
    }
    size_t aligned = align4(total);
    if (*offset + aligned > cap) {
        return NULL;
    }
    struct nlattr *attr = (struct nlattr *)(buf + *offset);
    attr->nla_len = (uint16_t)total;
    attr->nla_type = type;
    if (data_len > 0 && data != NULL) {
        memcpy((uint8_t *)attr + NLA_HDRLEN, data, data_len);
    }
    if (aligned > total) {
        memset((uint8_t *)attr + total, 0, aligned - total);
    }
    *offset += aligned;
    return attr;
}

static int send_nl(int fd, const void *buf, size_t len) {
    struct sockaddr_nl dst;
    memset(&dst, 0, sizeof(dst));
    dst.nl_family = AF_NETLINK;
    ssize_t sent;
    do {
        sent = sendto(fd, buf, len, 0, (struct sockaddr *)&dst, sizeof(dst));
    } while (sent < 0 && errno == EINTR);
    return (sent == (ssize_t)len) ? 0 : -1;
}

static int wait_ack(int fd, uint32_t expected_seq) {
    _Alignas(8) uint8_t ackbuf[4096];
    for (int tries = 0; tries < 8; tries++) {
        ssize_t n = recv(fd, ackbuf, sizeof(ackbuf), 0);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        size_t rem = (size_t)n;
        uint8_t *cur = ackbuf;
        while (rem >= NLMSG_HDRLEN) {
            struct nlmsghdr *nlh = (struct nlmsghdr *)cur;
            if (nlh->nlmsg_len < NLMSG_HDRLEN || nlh->nlmsg_len > rem) {
                break;
            }
            if (nlh->nlmsg_type == NLMSG_ERROR && nlh->nlmsg_seq == expected_seq) {
                if (nlh->nlmsg_len >= NLMSG_HDRLEN + sizeof(struct nlmsgerr)) {
                    struct nlmsgerr err;
                    memcpy(&err, cur + NLMSG_HDRLEN, sizeof(err));
                    if (err.error == 0) {
                        return 0;
                    }
                    errno = -err.error;
                    return -1;
                }
            }
            size_t step = align4(nlh->nlmsg_len);
            if (step >= rem) break;
            cur += step;
            rem -= step;
        }
    }
    return 0;
}

static uint32_t g_seq = 1;

static int nfq_send_cmd(int fd, uint16_t queue_num, uint8_t family, uint8_t cmd, uint16_t pf, int need_ack) {
    _Alignas(8) uint8_t buf[256];
    memset(buf, 0, sizeof(buf));
    struct nlmsghdr *nlh = (struct nlmsghdr *)buf;
    struct nfgenmsg *nfg = (struct nfgenmsg *)(buf + NLMSG_HDRLEN);

    uint32_t seq = g_seq++;
    nlh->nlmsg_type = (uint16_t)((NFNL_SUBSYS_QUEUE << 8) | NFQNL_MSG_CONFIG);
    nlh->nlmsg_flags = NLM_F_REQUEST | (need_ack ? NLM_F_ACK : 0);
    nlh->nlmsg_seq = seq;

    nfg->nfgen_family = family;
    nfg->version = NFNETLINK_V0;
    nfg->res_id = htons(queue_num);

    size_t offset = NLMSG_HDRLEN + NLMSG_ALIGN(sizeof(struct nfgenmsg));
    struct nfqnl_msg_config_cmd cfg_cmd;
    memset(&cfg_cmd, 0, sizeof(cfg_cmd));
    cfg_cmd.command = cmd;
    cfg_cmd.pf = htons(pf);

    if (!nla_put_bytes(buf, &offset, sizeof(buf), NFQA_CFG_CMD, &cfg_cmd, sizeof(cfg_cmd))) {
        return -1;
    }
    nlh->nlmsg_len = (uint32_t)offset;

    if (send_nl(fd, buf, offset) < 0) {
        return -1;
    }
    return need_ack ? wait_ack(fd, seq) : 0;
}

static int nfq_set_mode_and_maxlen(int fd, uint16_t queue_num, uint32_t maxlen) {
    _Alignas(8) uint8_t buf[256];
    memset(buf, 0, sizeof(buf));
    struct nlmsghdr *nlh = (struct nlmsghdr *)buf;
    struct nfgenmsg *nfg = (struct nfgenmsg *)(buf + NLMSG_HDRLEN);

    uint32_t seq = g_seq++;
    nlh->nlmsg_type = (uint16_t)((NFNL_SUBSYS_QUEUE << 8) | NFQNL_MSG_CONFIG);
    nlh->nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK;
    nlh->nlmsg_seq = seq;

    nfg->nfgen_family = AF_UNSPEC;
    nfg->version = NFNETLINK_V0;
    nfg->res_id = htons(queue_num);

    size_t offset = NLMSG_HDRLEN + NLMSG_ALIGN(sizeof(struct nfgenmsg));
    struct nfqnl_msg_config_params params;
    memset(&params, 0, sizeof(params));
    params.copy_range = htonl(0xffffu);
    params.copy_mode = NFQNL_COPY_PACKET;

    if (!nla_put_bytes(buf, &offset, sizeof(buf), NFQA_CFG_PARAMS, &params, sizeof(params))) {
        return -1;
    }
    uint32_t ml_be = htonl(maxlen);
    if (!nla_put_bytes(buf, &offset, sizeof(buf), NFQA_CFG_QUEUE_MAXLEN, &ml_be, sizeof(ml_be))) {
        return -1;
    }
    nlh->nlmsg_len = (uint32_t)offset;

    if (send_nl(fd, buf, offset) < 0) {
        return -1;
    }
    return wait_ack(fd, seq);
}

static void nfq_enable_fail_open(int fd, uint16_t queue_num) {
#if defined(NFQA_CFG_FLAGS) && defined(NFQA_CFG_MASK) && defined(NFQA_CFG_F_FAIL_OPEN)
    _Alignas(8) uint8_t buf[256];
    memset(buf, 0, sizeof(buf));
    struct nlmsghdr *nlh = (struct nlmsghdr *)buf;
    struct nfgenmsg *nfg = (struct nfgenmsg *)(buf + NLMSG_HDRLEN);

    uint32_t seq = g_seq++;
    nlh->nlmsg_type = (uint16_t)((NFNL_SUBSYS_QUEUE << 8) | NFQNL_MSG_CONFIG);
    nlh->nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK;
    nlh->nlmsg_seq = seq;

    nfg->nfgen_family = AF_UNSPEC;
    nfg->version = NFNETLINK_V0;
    nfg->res_id = htons(queue_num);

    size_t offset = NLMSG_HDRLEN + NLMSG_ALIGN(sizeof(struct nfgenmsg));
    uint32_t flags = htonl(NFQA_CFG_F_FAIL_OPEN);
    uint32_t mask = htonl(NFQA_CFG_F_FAIL_OPEN);
    if (!nla_put_bytes(buf, &offset, sizeof(buf), NFQA_CFG_FLAGS, &flags, sizeof(flags))) {
        return;
    }
    if (!nla_put_bytes(buf, &offset, sizeof(buf), NFQA_CFG_MASK, &mask, sizeof(mask))) {
        return;
    }
    nlh->nlmsg_len = (uint32_t)offset;
    if (send_nl(fd, buf, offset) == 0) {
        if (wait_ack(fd, seq) < 0) {
            log_err("Info: fail-open not enabled: %s\n", strerror(errno));
        }
    }
#else
    (void)fd;
    (void)queue_num;
#endif
}

static void ipv4_recompute_checksum(uint8_t *hdr, uint8_t ihl) {
    hdr[10] = 0;
    hdr[11] = 0;
    uint32_t sum = 0;
    for (uint8_t i = 0; i < ihl; i += 2) {
        uint16_t word = (uint16_t)(((uint16_t)hdr[i] << 8) | (uint16_t)hdr[i + 1]);
        sum += word;
    }
    while (sum >> 16) {
        sum = (sum & 0xFFFFu) + (sum >> 16);
    }
    uint16_t csum = (uint16_t)(~sum & 0xFFFFu);
    hdr[10] = (uint8_t)(csum >> 8);
    hdr[11] = (uint8_t)(csum & 0xFFu);
}

static int write_pidfile(const char *path) {
    if (!path || path[0] == '\0') return 0;
    FILE *fp = fopen(path, "w");
    if (!fp) return -1;
    fprintf(fp, "%ld\n", (long)getpid());
    fclose(fp);
    return 0;
}

static int parse_int_arg(const char *s, int min_val, int max_val, int *out) {
    char *end = NULL;
    errno = 0;
    long v = strtol(s, &end, 10);
    if (errno != 0 || end == s || *end != '\0' || v < min_val || v > max_val) {
        return -1;
    }
    *out = (int)v;
    return 0;
}

static int daemonize_with_sync(const char *logfile) {
    int sync_pipe[2];
    if (pipe(sync_pipe) < 0) {
        log_err("pipe failed: %s\n", strerror(errno));
        return -1;
    }

    pid_t pid = fork();
    if (pid < 0) {
        log_err("first fork failed: %s\n", strerror(errno));
        close(sync_pipe[0]);
        close(sync_pipe[1]);
        return -1;
    }
    if (pid > 0) {
        close(sync_pipe[1]);
        char status[256];
        ssize_t n = 0;
        size_t total = 0;
        while (total + 1 < sizeof(status)) {
            n = read(sync_pipe[0], status + total, sizeof(status) - 1 - total);
            if (n < 0) {
                if (errno == EINTR) continue;
                break;
            }
            if (n == 0) break;
            total += (size_t)n;
        }
        status[total] = '\0';
        close(sync_pipe[0]);
        if (strncmp(status, "OK", 2) == 0) {
            _exit(0);
        }
        if (total > 0) {
            log_err("%s", status);
        } else {
            log_err("Daemon failed to start\n");
        }
        _exit(1);
    }

    /* First child */
    close(sync_pipe[0]);
    if (setsid() < 0) {
        report_startup_result(sync_pipe[1], "setsid failed\n");
        _exit(1);
    }
    signal(SIGHUP, SIG_IGN);

    pid_t pid2 = fork();
    if (pid2 < 0) {
        report_startup_result(sync_pipe[1], "second fork failed\n");
        _exit(1);
    }
    if (pid2 > 0) {
        _exit(0);
    }

    /* Grandchild reparented to init */
    if (chdir("/") < 0) {
        /* ignore */
    }
    umask(022);

    int devnull = open("/dev/null", O_RDONLY);
    if (devnull >= 0) {
        dup2(devnull, STDIN_FILENO);
        if (devnull > STDERR_FILENO) close(devnull);
    }

    int out_fd = -1;
    if (logfile && logfile[0] != '\0') {
        out_fd = open(logfile, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    }
    if (out_fd < 0) {
        out_fd = open("/dev/null", O_WRONLY);
    }
    if (out_fd >= 0) {
        dup2(out_fd, STDOUT_FILENO);
        dup2(out_fd, STDERR_FILENO);
        if (out_fd > STDERR_FILENO) close(out_fd);
    }

    return sync_pipe[1];
}

int main(int argc, char **argv) {
    int queue_num = 64;
    int target_ttl = 64;
    int ipv6_enabled = 1;
    int daemon_mode = 0;
    const char *pidfile = NULL;
    const char *logfile = NULL;

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--queue") == 0 && i + 1 < argc) {
            if (parse_int_arg(argv[++i], 0, 65535, &queue_num) < 0) {
                log_err("Invalid --queue\n");
                return 2;
            }
        } else if (strcmp(argv[i], "--ttl") == 0 && i + 1 < argc) {
            if (parse_int_arg(argv[++i], 1, 255, &target_ttl) < 0) {
                log_err("Invalid --ttl\n");
                return 2;
            }
        } else if (strcmp(argv[i], "--ipv6") == 0 && i + 1 < argc) {
            if (parse_int_arg(argv[++i], 0, 1, &ipv6_enabled) < 0) {
                log_err("Invalid --ipv6\n");
                return 2;
            }
        } else if (strcmp(argv[i], "--pidfile") == 0 && i + 1 < argc) {
            pidfile = argv[++i];
        } else if (strcmp(argv[i], "--logfile") == 0 && i + 1 < argc) {
            logfile = argv[++i];
        } else if (strcmp(argv[i], "--daemon") == 0) {
            daemon_mode = 1;
        } else {
            log_err("Unknown arg: %s\n", argv[i]);
            return 2;
        }
    }

    int sync_fd = -1;
    if (daemon_mode) {
        sync_fd = daemonize_with_sync(logfile);
        if (sync_fd < 0) {
            return 1;
        }
    }

    g_pidfile = pidfile;
    signal(SIGHUP, SIG_IGN);
    signal(SIGPIPE, SIG_IGN);
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = handle_signal;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);

    int fd = socket(AF_NETLINK, SOCK_RAW, NETLINK_NETFILTER);
    if (fd < 0) {
        char msg[192];
        snprintf(msg, sizeof(msg), "socket(NETLINK_NETFILTER) failed: %s\n", strerror(errno));
        log_err("%s", msg);
        report_startup_result(sync_fd, msg);
        return 1;
    }

    int bufsize = 4 * 1024 * 1024;
#ifdef SO_RCVBUFFORCE
    if (setsockopt(fd, SOL_SOCKET, SO_RCVBUFFORCE, &bufsize, sizeof(bufsize)) < 0) {
        setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &bufsize, sizeof(bufsize));
    }
#else
    setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &bufsize, sizeof(bufsize));
#endif
#ifdef SO_SNDBUFFORCE
    if (setsockopt(fd, SOL_SOCKET, SO_SNDBUFFORCE, &bufsize, sizeof(bufsize)) < 0) {
        setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &bufsize, sizeof(bufsize));
    }
#else
    setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &bufsize, sizeof(bufsize));
#endif
    int no_enobufs = 1;
    setsockopt(fd, SOL_NETLINK, NETLINK_NO_ENOBUFS, &no_enobufs, sizeof(no_enobufs));

    struct timeval tv;
    tv.tv_sec = 2;
    tv.tv_usec = 0;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

    struct sockaddr_nl local;
    memset(&local, 0, sizeof(local));
    local.nl_family = AF_NETLINK;
    if (bind(fd, (struct sockaddr *)&local, sizeof(local)) < 0) {
        char msg[192];
        snprintf(msg, sizeof(msg), "bind(netlink) failed: %s\n", strerror(errno));
        log_err("%s", msg);
        report_startup_result(sync_fd, msg);
        close(fd);
        return 1;
    }

    /* Reset previous PF bindings (ignore ENOENT/errors on unbind) */
    nfq_send_cmd(fd, 0, AF_UNSPEC, NFQNL_CFG_CMD_PF_UNBIND, AF_INET, 1);
    if (nfq_send_cmd(fd, 0, AF_UNSPEC, NFQNL_CFG_CMD_PF_BIND, AF_INET, 1) < 0) {
        char msg[192];
        snprintf(msg, sizeof(msg), "PF_BIND AF_INET failed: %s\n", strerror(errno));
        log_err("%s", msg);
        report_startup_result(sync_fd, msg);
        close(fd);
        return 1;
    }
    if (ipv6_enabled) {
        nfq_send_cmd(fd, 0, AF_UNSPEC, NFQNL_CFG_CMD_PF_UNBIND, AF_INET6, 1);
        if (nfq_send_cmd(fd, 0, AF_UNSPEC, NFQNL_CFG_CMD_PF_BIND, AF_INET6, 1) < 0) {
            log_err("PF_BIND AF_INET6 failed (continuing IPv4 only): %s\n", strerror(errno));
            ipv6_enabled = 0;
        }
    }

    if (nfq_send_cmd(fd, (uint16_t)queue_num, AF_UNSPEC, NFQNL_CFG_CMD_BIND, 0, 1) < 0) {
        char msg[192];
        snprintf(msg, sizeof(msg), "BIND queue %d failed: %s\n", queue_num, strerror(errno));
        log_err("%s", msg);
        report_startup_result(sync_fd, msg);
        close(fd);
        return 1;
    }

    if (nfq_set_mode_and_maxlen(fd, (uint16_t)queue_num, 8192) < 0) {
        char msg[192];
        snprintf(msg, sizeof(msg), "SET_MODE queue %d failed: %s\n", queue_num, strerror(errno));
        log_err("%s", msg);
        report_startup_result(sync_fd, msg);
        nfq_send_cmd(fd, (uint16_t)queue_num, AF_UNSPEC, NFQNL_CFG_CMD_UNBIND, 0, 0);
        close(fd);
        return 1;
    }

    nfq_enable_fail_open(fd, (uint16_t)queue_num);

    if (write_pidfile(pidfile) < 0) {
        log_err("Warning: could not write pidfile %s: %s\n", pidfile, strerror(errno));
    }

    report_startup_result(sync_fd, "OK\n");

    /* Clear receive timeout so idle loop sleeps with zero CPU wakeups and zero audit spam;
       SIGTERM/SIGINT without SA_RESTART still interrupts recv() immediately. */
    struct timeval tv_none;
    tv_none.tv_sec = 0;
    tv_none.tv_usec = 0;
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv_none, sizeof(tv_none));

    _Alignas(8) static uint8_t rxbuf[131072];
    _Alignas(8) static uint8_t txbuf[131072];

    while (g_running) {
        ssize_t n = recv(fd, rxbuf, sizeof(rxbuf), 0);
        if (n < 0) {
            if (errno == EINTR || errno == EAGAIN || errno == EWOULDBLOCK ||
                errno == ENOBUFS || errno == ENOMEM) {
                continue;
            }
            log_err("recv failed: %s\n", strerror(errno));
            break;
        }
        if (n == 0) {
            continue;
        }

        size_t rem = (size_t)n;
        uint8_t *cur = rxbuf;
        while (rem >= NLMSG_HDRLEN) {
            struct nlmsghdr *nlh = (struct nlmsghdr *)cur;
            if (nlh->nlmsg_len < NLMSG_HDRLEN || nlh->nlmsg_len > rem) {
                break;
            }
            size_t step = align4(nlh->nlmsg_len);

            uint16_t subsys = (uint16_t)(nlh->nlmsg_type >> 8);
            uint16_t msg_type = (uint16_t)(nlh->nlmsg_type & 0xFFu);
            size_t attr_offset = NLMSG_HDRLEN + NLMSG_ALIGN(sizeof(struct nfgenmsg));

            if (nlh->nlmsg_type != NLMSG_NOOP &&
                nlh->nlmsg_type != NLMSG_DONE &&
                nlh->nlmsg_type != NLMSG_ERROR &&
                subsys == NFNL_SUBSYS_QUEUE &&
                msg_type == NFQNL_MSG_PACKET &&
                nlh->nlmsg_len > attr_offset) {

                int has_pkt_hdr = 0;
                struct nfqnl_msg_packet_hdr pkt_hdr;
                memset(&pkt_hdr, 0, sizeof(pkt_hdr));
                uint8_t *payload = NULL;
                size_t payload_len = 0;

                size_t rem_attr = nlh->nlmsg_len - attr_offset;
                uint8_t *attr_cur = cur + attr_offset;
                while (rem_attr >= NLA_HDRLEN) {
                    struct nlattr *attr = (struct nlattr *)attr_cur;
                    if (attr->nla_len < NLA_HDRLEN || attr->nla_len > rem_attr) {
                        break;
                    }
                    uint16_t atype = (uint16_t)(attr->nla_type & NLA_TYPE_MASK);
                    size_t alen = (size_t)attr->nla_len - NLA_HDRLEN;
                    uint8_t *adata = attr_cur + NLA_HDRLEN;
                    if (atype == NFQA_PACKET_HDR && alen >= sizeof(struct nfqnl_msg_packet_hdr)) {
                        memcpy(&pkt_hdr, adata, sizeof(pkt_hdr));
                        has_pkt_hdr = 1;
                    } else if (atype == NFQA_PAYLOAD) {
                        payload = adata;
                        payload_len = alen;
                    }
                    size_t astep = align4(attr->nla_len);
                    if (astep >= rem_attr) break;
                    attr_cur += astep;
                    rem_attr -= astep;
                }

                if (has_pkt_hdr) {
                    int modified = 0;
                    if (payload && payload_len >= 20) {
                        uint8_t ver = (uint8_t)(payload[0] >> 4);
                        if (ver == 4) {
                            uint8_t ihl = (uint8_t)((payload[0] & 0x0Fu) * 4u);
                            if (ihl >= 20 && ihl <= payload_len && payload[8] != (uint8_t)target_ttl) {
                                payload[8] = (uint8_t)target_ttl;
                                ipv4_recompute_checksum(payload, ihl);
                                modified = 1;
                            }
                        } else if (ver == 6 && ipv6_enabled && payload_len >= 40) {
                            if (payload[7] != (uint8_t)target_ttl) {
                                payload[7] = (uint8_t)target_ttl;
                                modified = 1;
                            }
                        }
                    }

                    struct nlmsghdr *vnl = (struct nlmsghdr *)txbuf;
                    struct nfgenmsg *vnfg = (struct nfgenmsg *)(txbuf + NLMSG_HDRLEN);
                    vnl->nlmsg_type = (uint16_t)((NFNL_SUBSYS_QUEUE << 8) | NFQNL_MSG_VERDICT);
                    vnl->nlmsg_flags = NLM_F_REQUEST;
                    vnl->nlmsg_seq = 0;
                    vnl->nlmsg_pid = 0;

                    vnfg->nfgen_family = AF_UNSPEC;
                    vnfg->version = NFNETLINK_V0;
                    vnfg->res_id = htons((uint16_t)queue_num);

                    size_t out_off = NLMSG_HDRLEN + NLMSG_ALIGN(sizeof(struct nfgenmsg));
                    struct nfqnl_msg_verdict_hdr vh;
                    vh.verdict = htonl(NF_ACCEPT);
                    vh.id = pkt_hdr.packet_id;

                    if (nla_put_bytes(txbuf, &out_off, sizeof(txbuf), NFQA_VERDICT_HDR, &vh, sizeof(vh))) {
                        if (modified && payload && payload_len > 0) {
                            if (!nla_put_bytes(txbuf, &out_off, sizeof(txbuf), NFQA_PAYLOAD, payload, payload_len)) {
                                /* Send accept without payload if buffer somehow overflowed */
                                out_off = NLMSG_HDRLEN + NLMSG_ALIGN(sizeof(struct nfgenmsg));
                                nla_put_bytes(txbuf, &out_off, sizeof(txbuf), NFQA_VERDICT_HDR, &vh, sizeof(vh));
                            }
                        }
                        vnl->nlmsg_len = (uint32_t)out_off;
                        send_nl(fd, txbuf, out_off);
                    }
                }
            }

            if (step >= rem) break;
            cur += step;
            rem -= step;
        }
    }

    nfq_send_cmd(fd, (uint16_t)queue_num, AF_UNSPEC, NFQNL_CFG_CMD_UNBIND, 0, 0);
    close(fd);
    if (g_pidfile && g_pidfile[0] != '\0') {
        unlink(g_pidfile);
    }
    return 0;
}
