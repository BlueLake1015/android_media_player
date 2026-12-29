cmake_minimum_required(VERSION 3.22)
project(xvcore C)

get_filename_component(XV_FFMPEG_DIR "${CMAKE_CURRENT_LIST_DIR}/../../../ffmpeg" ABSOLUTE)
file(GLOB XV_FFMPEG_PATCHES "${XV_FFMPEG_DIR}/patches/*.patch")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS
    "${XV_FFMPEG_DIR}/config.sh" "${XV_FFMPEG_DIR}/build.sh" ${XV_FFMPEG_PATCHES})

execute_process(
    COMMAND "${XV_FFMPEG_DIR}/build.sh"
        "${ANDROID_ABI}" "${ANDROID_NATIVE_API_LEVEL}" "${ANDROID_NDK}" "${XV_FFMPEG_CACHE}"
    OUTPUT_VARIABLE XV_FFMPEG_OUTPUT
    RESULT_VARIABLE XV_FFMPEG_RESULT
    OUTPUT_STRIP_TRAILING_WHITESPACE)
if(NOT XV_FFMPEG_RESULT EQUAL 0)
    message(FATAL_ERROR "FFmpeg build failed for ${ANDROID_ABI}")
endif()
string(REGEX REPLACE ".*\n" "" XV_FFMPEG_PREFIX "${XV_FFMPEG_OUTPUT}")

add_library(xvcore SHARED xvcore_ffmpeg.c)
target_include_directories(xvcore PRIVATE "${XV_FFMPEG_PREFIX}/include")
target_compile_options(xvcore PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_libraries(xvcore PRIVATE
    "${XV_FFMPEG_PREFIX}/lib/libavformat.a"
    "${XV_FFMPEG_PREFIX}/lib/libavcodec.a"
    "${XV_FFMPEG_PREFIX}/lib/libswresample.a"
    "${XV_FFMPEG_PREFIX}/lib/libswscale.a"
    "${XV_FFMPEG_PREFIX}/lib/libavutil.a"
    jnigraphics log m z)
# libvlc.so contains its own FFmpeg, so none of these symbols may be exported.
target_link_options(xvcore PRIVATE
    -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-Bsymbolic -Wl,-z,max-page-size=16384)
