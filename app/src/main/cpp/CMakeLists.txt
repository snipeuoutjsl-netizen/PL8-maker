cmake_minimum_required(VERSION 3.22.1)
project(pl8engine CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Shared, platform-independent engine (also built and tested on desktop).
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../engine ${CMAKE_BINARY_DIR}/engine)

find_package(oboe REQUIRED CONFIG)

add_library(pl8engine SHARED
    OboePlayer.cpp
    jni_bridge.cpp
)
target_compile_options(pl8engine PRIVATE -Wall -O2)
target_link_libraries(pl8engine PRIVATE pl8_core oboe::oboe android log)
