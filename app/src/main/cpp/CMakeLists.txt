cmake_minimum_required(VERSION 3.22.1)
project(riffforge CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

find_package(oboe REQUIRED CONFIG)  # prefab package from the Oboe AAR

include(nam.cmake)
add_nam(nam)
target_compile_options(nam PRIVATE -fvisibility=hidden)
target_compile_definitions(nam PUBLIC NDEBUG)

add_library(riffforge SHARED
    jni/jni_bridge.cpp
    audio/AudioEngine.cpp
    core/Arrangement.cpp
    core/EngineCore.cpp
    core/Flex.cpp
    core/Instruments.cpp
    core/Offline.cpp
    core/Recorder.cpp
    core/Sample.cpp
    core/Streamer.cpp
    core/Synth.cpp
    core/Voice.cpp core/Wavetables.cpp
    core/Fx.cpp
    core/FxMore.cpp
    core/Room.cpp
    core/Neural.cpp)

# Optimise even in debug builds: an -O0 callback underruns and hides real latency.
target_compile_options(riffforge PRIVATE -Wall -Wextra -Wno-missing-field-initializers
    -O3 -fno-math-errno -fvisibility=hidden)
target_include_directories(riffforge PRIVATE audio)
target_include_directories(riffforge SYSTEM PRIVATE third_party/signalsmith)
target_link_libraries(riffforge PRIVATE nam oboe::oboe android log)

# RiffForge-fex also runs Windows plug-ins: see fex/README.md.
if(RIFF_FEX)
  set(TOP ${CMAKE_CURRENT_LIST_DIR}/../../../..)
  target_sources(riffforge PRIVATE jni/guests_jni.cpp jni/screen_jni.cpp ${TOP}/desktop/cpp/GuestClient.cpp ${TOP}/desktop/cpp/guest/Wire.cpp)
  target_link_libraries(riffforge PRIVATE jnigraphics)
endif()
