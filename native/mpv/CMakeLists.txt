cmake_minimum_required(VERSION 3.22.1)
project(still_mpv_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED MPV_ARTIFACT_DIR)
    message(FATAL_ERROR "MPV_ARTIFACT_DIR must be set to the extracted Spyou-MPV backend directory")
endif()

add_library(mpv_still SHARED still_mpv_jni.cpp)

target_include_directories(mpv_still PRIVATE "${MPV_ARTIFACT_DIR}/include")

find_library(LOG_LIB log)

target_link_libraries(
    mpv_still
    PRIVATE
    "${MPV_ARTIFACT_DIR}/lib/libmpv.so"
    "${MPV_ARTIFACT_DIR}/lib/libavcodec.so"
    ${LOG_LIB}
    atomic
)

target_link_options(
    mpv_still
    PRIVATE
    -Wl,-O1,--icf=safe
    -Wl,-z,max-page-size=16384
)
