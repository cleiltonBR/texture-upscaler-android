cmake_minimum_required(VERSION 3.22.1)
project(upscaler_engine)

# NCNN pré-compilado oficial (release Tencent/ncnn 20261020, android-vulkan).
# Layout: ncnn-20261020-android-vulkan/<abi>/{include,lib}.
set(NCNN_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/ncnn/ncnn-20261020-android-vulkan/${ANDROID_ABI})
set(ncnn_DIR ${NCNN_ROOT}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)
message(STATUS "ncnn ${NCNN_VERSION} encontrado em ${NCNN_ROOT}")

add_library(upscaler_engine SHARED
    native_engine.cpp
    tile_pipeline.cpp
    png_codec.cpp
    libc_compat.cpp)

target_include_directories(upscaler_engine PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/stb)

# O alvo ncnn::ncnn já traz OpenMP estático, Threads, glslang, dl,
# android, jnigraphics e log (ver ncnn.cmake do pré-compilado).
target_link_libraries(upscaler_engine
    ncnn
    android
    log)
