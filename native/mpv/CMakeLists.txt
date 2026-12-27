cmake_minimum_required(VERSION 3.22.1)
project(still_mpv_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED MPV_PREFIX_DIR)
    message(FATAL_ERROR "MPV_PREFIX_DIR must be set to the built libmpv prefix directory")
endif()

add_library(mpv_still SHARED still_mpv_jni.cpp)

target_include_directories(mpv_still PRIVATE "${MPV_PREFIX_DIR}/include")

find_library(LOG_LIB log)

target_link_libraries(
    mpv_still
    PRIVATE
    "${MPV_PREFIX_DIR}/lib/libmpv.so"
    "${MPV_PREFIX_DIR}/lib/libavcodec.so"
    "${MPV_PREFIX_DIR}/lib/libswscale.so"
    ${LOG_LIB}
    atomic
)

target_link_options(
    mpv_still
    PRIVATE
    -Wl,-O1,--icf=safe
    -Wl,-z,max-page-size=16384
)
