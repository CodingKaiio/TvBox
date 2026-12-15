cmake_minimum_required(VERSION 3.10.2)

project(quickjs-android-wrapper)

set(QUICKJS_PATH "${CMAKE_CURRENT_SOURCE_DIR}/quickjs")

file(STRINGS "${QUICKJS_PATH}/VERSION" CONFIG_VERSION)

add_definitions(-DCONFIG_VERSION=\"${CONFIG_VERSION}\")

set(wrapper_src
        "cpp/quickjs_context_jni.cpp"
        "cpp/quickjs_wrapper.cpp"
        "cpp/quickjs_wrapper.h"
        "cpp/quickjs_extend_libraries.h"
        "cpp/quickjs_android.cpp"
)

set(quickjs_src
        "${QUICKJS_PATH}/cutils.c"
        "${QUICKJS_PATH}/cutils.h"
        "${QUICKJS_PATH}/libregexp-opcode.h"
        "${QUICKJS_PATH}/libregexp.c"
        "${QUICKJS_PATH}/libregexp.h"
        "${QUICKJS_PATH}/libunicode-table.h"
        "${QUICKJS_PATH}/libunicode.c"
        "${QUICKJS_PATH}/libunicode.h"
        "${QUICKJS_PATH}/list.h"
        "${QUICKJS_PATH}/quickjs-atom.h"
        "${QUICKJS_PATH}/quickjs-opcode.h"
        "${QUICKJS_PATH}/quickjs.c"
        "${QUICKJS_PATH}/quickjs.h"
)

add_library(
        quickjs-android-wrapper
        SHARED
        ${wrapper_src}
        ${quickjs_src}
)

find_library(
        log-lib
        log
)

target_link_libraries(
        quickjs-android-wrapper
        "-Wl,-z,max-page-size=16384"
        ${log-lib}
)
