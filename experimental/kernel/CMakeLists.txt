# SPDX-License-Identifier: GPL-3.0-or-later
# R117.1.4 independent Experimental22G100 kernel target. Production CMakeLists
# and target are untouched; this project only produces ikernel-22g100-exp.
cmake_minimum_required(VERSION 3.22)
project(idroid_exp22g100 LANGUAGES C CXX ASM)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../..")
set(KSRC "${REPO_ROOT}/kernel")

add_compile_options(-Wall -Wextra -Wno-unused-parameter -fno-exceptions -fno-rtti
                    -fno-stack-protector -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0)

add_executable(ikernel-22g100-exp
  ${CMAKE_CURRENT_SOURCE_DIR}/main_exp.cpp
  ${KSRC}/log.cpp
  ${KSRC}/darwin.cpp
  ${KSRC}/vm.cpp
  ${KSRC}/loader.cpp
  ${KSRC}/commpage.cpp
  ${KSRC}/counter.cpp
  ${KSRC}/path.cpp
  ${KSRC}/identity.cpp
  ${KSRC}/signals.cpp
  ${KSRC}/isa_compat.cpp
  ${KSRC}/entry.S
  ${KSRC}/trap.cpp
  ${KSRC}/bsd.cpp
  ${KSRC}/bsd_aio.cpp
  ${KSRC}/bsd_lock.cpp
  ${KSRC}/bsd_fd.cpp
  ${KSRC}/bsd_sysctl.cpp
  ${KSRC}/bsd_proc.cpp
  ${KSRC}/bsd_fs.cpp
  ${KSRC}/bsd_net.cpp
  ${KSRC}/bsd_if.cpp
  ${KSRC}/bsd_misc.cpp
  ${KSRC}/fileport.cpp
  ${KSRC}/codesign.cpp
  ${KSRC}/mach.cpp
  ${KSRC}/mig.cpp
  ${KSRC}/ipc.cpp
  ${KSRC}/iosurface.cpp
  ${KSRC}/gpu.cpp
  ${KSRC}/shm.cpp
  ${KSRC}/proc.cpp
  ${KSRC}/memobj.cpp
  ${KSRC}/iokit.cpp
  ${KSRC}/battery.cpp
  ${KSRC}/bluetooth.cpp
  ${KSRC}/torch.cpp
  ${KSRC}/wifi.cpp
  ${KSRC}/hostlink.cpp
  ${KSRC}/threads.cpp
  ${KSRC}/kevent.cpp
  ${KSRC}/wallpaper_jpeg.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/build_profile.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/sha512.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/sha256.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/ed25519.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/token.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/authorization.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/manifest.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/transport.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/hci_fail_closed.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/h4_transport.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/runtime.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/experimental_arguments.cpp
  ${CMAKE_CURRENT_SOURCE_DIR}/nonce_store.cpp
  ${CMAKE_CURRENT_BINARY_DIR}/wallpaper_jpeg.S
)
target_include_directories(ikernel-22g100-exp PRIVATE ${KSRC} ${CMAKE_CURRENT_SOURCE_DIR})
target_link_options(ikernel-22g100-exp PRIVATE -static)

include(${KSRC}/swap-build-config.cmake)
target_compile_definitions(ikernel-22g100-exp PRIVATE
  SWAP_PACE_EXPERIMENT=${IDROID_SWAP_PACE_EXPERIMENT}
  SWAP_DIAG_DETAIL=${IDROID_SWAP_DIAG_DETAIL}
  IDROID_EXPERIMENTAL_BUILD=1
  IDROID_EXPERIMENTAL_PROFILE="Experimental22G100")

set(wallpaper_src "${REPO_ROOT}/guest/wallpaper/jpeg_layer.c")
set(wallpaper_elf "${CMAKE_CURRENT_BINARY_DIR}/wallpaper_jpeg.elf")
set(wallpaper_bin "${CMAKE_CURRENT_BINARY_DIR}/wallpaper_jpeg.bin")
set(wallpaper_cflags)
if(CMAKE_C_COMPILER_TARGET)
  list(APPEND wallpaper_cflags "--target=${CMAKE_C_COMPILER_TARGET}")
endif()
if(CMAKE_C_COMPILER_ID STREQUAL "GNU")
  list(APPEND wallpaper_cflags -fno-tree-vectorize -fno-tree-slp-vectorize)
else()
  list(APPEND wallpaper_cflags -fno-vectorize -fno-slp-vectorize)
endif()
add_custom_command(OUTPUT "${wallpaper_bin}"
  COMMAND "${CMAKE_C_COMPILER}" ${wallpaper_cflags}
    -O2 -ffreestanding -ffixed-x18 -fno-stack-protector -fno-jump-tables
    -nostdlib -static
    -Wl,-e,export_layer -Wl,--no-undefined "${wallpaper_src}" -o "${wallpaper_elf}"
  COMMAND "${CMAKE_OBJCOPY}" -O binary --only-section=.text "${wallpaper_elf}" "${wallpaper_bin}"
  DEPENDS "${wallpaper_src}" "${REPO_ROOT}/guest/wallpaper/jpeg_abi.h"
  VERBATIM)
file(GENERATE OUTPUT "${CMAKE_CURRENT_BINARY_DIR}/wallpaper_jpeg.S" CONTENT
".section .rodata
.global wallpaper_jpeg_start, wallpaper_jpeg_end
wallpaper_jpeg_start:
.incbin \"${wallpaper_bin}\"
wallpaper_jpeg_end:
")
set_source_files_properties("${CMAKE_CURRENT_BINARY_DIR}/wallpaper_jpeg.S"
  PROPERTIES OBJECT_DEPENDS "${wallpaper_bin}")