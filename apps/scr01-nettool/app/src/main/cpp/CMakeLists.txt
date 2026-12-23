cmake_minimum_required(VERSION 3.22.1)
project(ttl_nfq C)

add_executable(ttl_nfq ttl_nfq.c)

target_compile_options(ttl_nfq PRIVATE -O2 -Wall -Wextra -fPIE)
target_link_options(ttl_nfq PRIVATE -pie)

set_target_properties(ttl_nfq PROPERTIES
    PREFIX "lib"
    OUTPUT_NAME "ttl_nfq"
    SUFFIX ".so"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
)
