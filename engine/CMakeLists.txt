cmake_minimum_required(VERSION 3.18)
project(pl8_engine CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Portable audio core shared by the Android app and the desktop tests.
add_library(pl8_core STATIC
    src/Engine.cpp
    src/Resampler.cpp
    src/Instruments.cpp
)
target_include_directories(pl8_core PUBLIC include)
if(NOT MSVC)
    target_compile_options(pl8_core PRIVATE -Wall -Wextra -O2 -ffast-math)
endif()

# Desktop tests (skipped when built for Android).
if(NOT ANDROID)
    enable_testing()
    find_package(Threads REQUIRED)
    add_executable(engine_tests tests/engine_tests.cpp)
    target_link_libraries(engine_tests PRIVATE pl8_core Threads::Threads)
    # Optional: -DPL8_SANITIZE=thread or -DPL8_SANITIZE=address
    if(PL8_SANITIZE)
        target_compile_options(pl8_core PRIVATE -fsanitize=${PL8_SANITIZE} -g)
        target_compile_options(engine_tests PRIVATE -fsanitize=${PL8_SANITIZE} -g)
        target_link_options(engine_tests PRIVATE -fsanitize=${PL8_SANITIZE})
    endif()
    add_test(NAME engine_tests COMMAND engine_tests)
endif()
