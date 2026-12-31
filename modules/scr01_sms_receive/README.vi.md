# SCR01 SMS Receive

<p>
  <a href="README.md"><img src="https://img.shields.io/badge/Language-English-2f363d?style=for-the-badge" alt="English"></a>
  <a href="README.vi.md"><img src="https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-Ti%E1%BA%BFng%20Vi%E1%BB%87t-1f6feb?style=for-the-badge" alt="Tiếng Việt"></a>
</p>

Module KernelSU gọn nhẹ giúp khôi phục gửi/nhận SMS trên SCR01, tích hợp sẵn bản sửa lỗi runtime theo nhà mạng cho **VinaPhone (`45202`)** và **Viettel (`45204`)**.

## Yêu cầu

| Mục | Yêu cầu |
| --- | --- |
| Thiết bị | Samsung SCR-01 / SM-H412J |
| Firmware | Đúng bản `SCR01KDU1AVK2` (mọi script đều kiểm tra cứng) |
| Android | 11 |
| Root | Bắt buộc; chưa root thì dùng [SCRoot](https://github.com/hackintoanetwork/SCRoot) để root nhanh |
| SIM | Hỗ trợ mọi nhà mạng; IMS APN tự đổi theo SIM đang lắp (có sửa riêng cho VinaPhone `45202` và Viettel `45204`) |

Cần có sẵn `/data/adb/ksu/bin/busybox` (đi kèm SCRoot / KernelSU-Next).

## Cơ chế hoạt động

Firmware gốc để `config_sms_capable=false` nên hệ thống không có SMS role và app nhắn tin không thể hoạt động. Mỗi lần boot, module sẽ tự động:

1. Chọn app SMS đích: ưu tiên **SCR01 Utilities** (`com.scr01.utilities` hoặc package ghim trong `/data/adb/scr01_sms_receive_state/target_app`), nếu không có thì fallback về **Fossify Messages** (`org.fossify.messages`). Nếu dùng Fossify mà máy chưa cài, script sẽ tự tải bản release chính thức (có kiểm tra URL cố định + SHA-256 trước và sau khi cài);
2. Bật lại khả năng SMS thông qua kênh theme overlay của chính Samsung (chỉ bind-mount ở runtime, không chỉnh sửa phân vùng);
3. Khởi tạo SMS role, cấp quyền cho app SMS đích và thêm vào Doze whitelist (nếu module thêm thì khi rollback sẽ gỡ sạch);
4. Tạo IMS APN riêng theo SIM đang lắp (`IP` / IPv4-only cho **VinaPhone `45202`**, `IPV4V6` cho các mạng khác) và tự động cập nhật/dọn dẹp khi đổi SIM;
5. Với **Viettel (`45204`)**, bind-mount `imsupdate_viettel.json` đè lên `/prism/etc/carriers/KDI/imsupdate.json` trong namespace của `init`, `system_server`, `zygote64`, `zygote` và `com.sec.imsservice` để thêm `"smsip"` vào `VIETTEL VOLTE` (`Viettel_VN`) trên `lte` và `wifi` (giữ nguyên `KDDI_JP`), sau đó khởi động lại `com.sec.imsservice` nếu có thay đổi. Đổi sang SIM khác hoặc chạy `rollback.sh` sẽ tự gỡ qua `drop_viettel_ims()`;
6. Bật switch IMS `volte`/`smsip` (có bổ sung baseline nếu ban đầu là `unknown`) và khởi động lại `com.android.phone` đúng 1 lần mỗi boot sau khi launcher `HOME` mặc định sẵn sàng để làm mới cache nhận tin;
7. Nếu máy có cài và bật Surfing, module sẽ chèn rule RETURN cho UID 1000 ở đầu 4 chain proxy/DNS của Surfing (kiểm tra cả trước và sau khi restart phone) để việc đăng ký IMS không bị TPROXY bắt nhầm. Watcher chạy nền sẽ giữ rule này nếu chain bị dựng lại và tự dừng khi tắt/gỡ Surfing hoặc sau khi chạy `rollback.sh`.

Nếu gặp lỗi tạm thời, module chỉ ghi log và thử lại ở lần boot sau. Mọi thay đổi đều ở runtime có nhật ký theo từng mục, không đụng phân vùng hệ thống và có thể hoàn tác sạch bằng `rollback.sh`. Tác dụng phụ duy nhất nhìn thấy được là màu nhấn hệ thống chuyển sang Cinnamon.

## Cài đặt

```sh
adb push scr01_sms_receive-v0.1.9.zip /data/local/tmp/
adb shell "su -c 'ksud module install /data/local/tmp/scr01_sms_receive-v0.1.9.zip'"
adb reboot
```

Sau khi reboot, chờ khoảng 2–5 phút; thấy dòng `Active:` trong `/data/adb/scr01_sms_receive_state/run.log` là thành công.

## Một số hạn chế đã biết

- Khoảng 2–5 phút đầu sau khi reboot, gửi tin có thể báo "no service" — cứ chờ thêm một chút.
- Gửi SMS phụ thuộc vào trạng thái đăng ký IMS (nhận tin không bị ảnh hưởng); nếu cấu hình 5G bị lỗi làm IMS không đăng ký được, hãy làm lại phần phụ lục bên dưới rồi reboot.
- Tiến trình phone khởi động lại 1 lần mỗi boot nên dữ liệu di động / hotspot có thể chớp vài giây.
- Bật `volte` không đồng nghĩa với việc gọi thoại hoạt động.
- Đổi SIM được tự động xử lý ở lần boot tiếp theo (từ `v0.1.6+` tự xóa IMS APN cũ và tạo mới theo SIM; từ `v0.1.8+` tự mount/unmount `imsupdate_viettel.json` cho Viettel `45204`).

## Rollback và gỡ cài đặt

```sh
# Khôi phục toàn bộ (role, switch, APN, Doze whitelist, mount Viettel IMS, overlay, bind, rule Surfing); giữ lại module
adb shell "su -c '/data/adb/ksu/bin/busybox sh /data/adb/modules/scr01_sms_receive/rollback.sh'"

# Muốn gỡ hẳn: chạy rollback trước, rồi Uninstall trong KernelSU Manager
```

Sau khi rollback hãy reboot 1 lần để xóa cache của tiến trình phone; thư mục state được giữ lại để tiện kiểm tra và bạn có thể xóa thủ công nếu muốn.

## Phụ lục: bật 5G (Samsung Service Mode)

Mặc định máy chỉ bám 4G; làm theo các bước sau để bật 5G (gồm cả SA) ở tầng modem (có hiệu lực sau khi reboot):

1. Cài đặt → Giới thiệu → Trạng thái → Số điện thoại — **bấm nhanh 10 lần** để vào DRParser Mode;
2. Nhập `*#0011#` để vào Service Mode;
3. Bấm menu góc trên phải → Back 1 lần → Key input;
4. Nhập chữ `Q` in hoa rồi xác nhận, chờ khoảng 1 phút để hiện menu chính;
5. Vào `[2] UE SETTING & INFO` → `[1] SETTING` → `[1] PROTOCOL` → `[9] NR` → `[2] allow list control` → `[2] allow list off` (báo APLY thành công); bấm menu góc trên phải, Back 2 lần về menu cha;
6. Vào `[1] nr5g sa/nsa mode control` → `[1] sa/nsa enable` rồi reboot máy khi được hỏi.

*(Để gõ chữ `Q` in hoa trên bàn phím 9 phím mặc định: bấm biểu tượng quả địa cầu ở góc dưới trái để chuyển sang tiếng Anh, bấm `A/a` để viết hoa rồi bấm `PQRS` 2 lần.)*

## Ghi nhận & Tham khảo

- Duy trì cho nhà mạng Việt Nam & tích hợp **SCR01 Utilities** bởi **quydang04** ([quydang04/SCR01-Modules](https://github.com/quydang04/SCR01-Modules))
- Module SMS gốc trên SCR01 của **Earrmouth** (https://github.com/earrmouth) và các bản vá ổn định từ **Aaron** ([27Aaron/SCR01-SMS-Receive](https://github.com/27Aaron/SCR01-SMS-Receive), `v0.2.2`)
- Bản sửa `smsip` trong `imsupdate.json` cho Viettel `45204` tham khảo từ **DUY NGUYEN** (`SCR01-SMS-Vietnam`)
- Fossify Messages: <https://github.com/FossifyOrg/Messages> (GPL-3.0, tải từ release chính thức)
- Môi trường root: [SCRoot](https://github.com/hackintoanetwork/SCRoot) / KernelSU-Next có sẵn trên máy; module không chứa thành phần root nào.
- Overlay đi kèm được tạo từ theme overlay gốc của firmware, chỉ thêm duy nhất `bool/config_sms_capable=true`.
