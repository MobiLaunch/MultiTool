cmake_minimum_required(VERSION 3.22.1)
project(multitool_wim LANGUAGES C)
include(ExternalProject)
if(NOT ANDROID)
    message(FATAL_ERROR "The wimlib JNI bridge must be built with the Android NDK.")
endif()
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(WIMLIB_HOST "aarch64-linux-android")
    set(WIMLIB_TARGET "aarch64-linux-android")
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(WIMLIB_HOST "x86_64-linux-android")
    set(WIMLIB_TARGET "x86_64-linux-android")
else()
    message(FATAL_ERROR "Unsupported MultiTool native ABI: ${ANDROID_ABI}")
endif()
if(NOT CMAKE_SYSROOT OR NOT CMAKE_C_COMPILER OR NOT CMAKE_C_COMPILER_TARGET)
    message(FATAL_ERROR "Android NDK compiler and sysroot are required for wimlib.")
endif()
set(WIMLIB_SOURCE_DIR "${CMAKE_CURRENT_BINARY_DIR}/wimlib-src")
set(WIMLIB_OUTPUT_DIR "${CMAKE_CURRENT_BINARY_DIR}/wimlib-output")
set(WIMLIB_CC_WRAPPER "${CMAKE_CURRENT_BINARY_DIR}/wimlib-android-cc.sh")
file(WRITE "${WIMLIB_CC_WRAPPER}" "#!/bin/sh\nexec \"${CMAKE_C_COMPILER}\" --target=${CMAKE_C_COMPILER_TARGET} --sysroot=\"${CMAKE_SYSROOT}\" -fuse-ld=lld \"$@\"\n")
file(CHMOD "${WIMLIB_CC_WRAPPER}" PERMISSIONS OWNER_READ OWNER_WRITE OWNER_EXECUTE GROUP_READ GROUP_EXECUTE WORLD_READ WORLD_EXECUTE)
file(MAKE_DIRECTORY "${WIMLIB_OUTPUT_DIR}")
ExternalProject_Add(wimlib_external
    URL https://wimlib.net/downloads/wimlib-1.14.5.tar.gz
    URL_HASH SHA256=84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194
    SOURCE_DIR "${WIMLIB_SOURCE_DIR}"
    CONFIGURE_COMMAND ""
    BUILD_COMMAND ${CMAKE_COMMAND} -E env
        "CC=${WIMLIB_CC_WRAPPER}" "AR=${CMAKE_AR}" "RANLIB=${CMAKE_RANLIB}" "CFLAGS=${CMAKE_C_FLAGS} -D__BIONIC_NO_PAGE_SIZE_MACRO -O2 -fPIC" "LDFLAGS=-fuse-ld=lld -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
        sh "${CMAKE_CURRENT_LIST_DIR}/build_wimlib.sh" "<SOURCE_DIR>" "${WIMLIB_OUTPUT_DIR}" "${WIMLIB_HOST}"
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS "${WIMLIB_OUTPUT_DIR}/libwim.so"
    LOG_DOWNLOAD ON
    LOG_BUILD OFF
    USES_TERMINAL_BUILD TRUE
)
add_library(wimlib SHARED IMPORTED GLOBAL)
set_target_properties(wimlib PROPERTIES IMPORTED_LOCATION "${WIMLIB_OUTPUT_DIR}/libwim.so")
add_library(multitool_wim SHARED wim_jni.c)
target_include_directories(multitool_wim PRIVATE "${WIMLIB_SOURCE_DIR}/include")
target_link_libraries(multitool_wim PRIVATE wimlib)
add_dependencies(multitool_wim wimlib_external)
target_compile_definitions(multitool_wim PRIVATE __BIONIC_NO_PAGE_SIZE_MACRO)
target_link_options(multitool_wim PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)
set_target_properties(multitool_wim PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED YES)
