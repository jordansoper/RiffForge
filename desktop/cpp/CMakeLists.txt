# The sound engine of the Android app, for Windows, macOS and Linux.
cmake_minimum_required(VERSION 3.22.1)
project(riffforge_desktop C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_C_VISIBILITY_PRESET hidden)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()
if(CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
  add_compile_options(-msse4.2)  # every 64-bit processor of the last fifteen years
endif()

set(ENGINE ${CMAKE_CURRENT_LIST_DIR}/../../app/src/main/cpp)
include(${ENGINE}/nam.cmake)
add_nam(nam)
target_compile_options(nam PRIVATE -fvisibility=hidden)
target_compile_definitions(nam PUBLIC NDEBUG)

# jni.h comes with any JDK, and jni_md.h is in a folder of its own for each system.
if(NOT JNI_INCLUDE)
  set(JNI_INCLUDE $ENV{JAVA_HOME}/include)
endif()
set(JNI_SYSTEM linux)
if(WIN32)
  set(JNI_SYSTEM win32)
elseif(APPLE)
  set(JNI_SYSTEM darwin)
endif()

file(GLOB CORE CONFIGURE_DEPENDS ${ENGINE}/core/*.cpp)
add_library(riffforge SHARED ${CORE} ${ENGINE}/jni/jni_bridge.cpp AudioEngine.cpp desktop_bridge.cpp miniaudio.c)
target_compile_options(riffforge PRIVATE -O3 -fno-math-errno -fvisibility=hidden $<$<COMPILE_LANGUAGE:C>:-w>
  $<$<COMPILE_LANGUAGE:CXX>:-Wall -Wextra -Wno-missing-field-initializers>)
target_include_directories(riffforge PRIVATE ${CMAKE_CURRENT_LIST_DIR})
target_include_directories(riffforge SYSTEM PRIVATE ${ENGINE}/third_party/signalsmith third_party ${JNI_INCLUDE} ${JNI_INCLUDE}/${JNI_SYSTEM})
target_link_libraries(riffforge PRIVATE nam)
if(WIN32)
  set_target_properties(riffforge PROPERTIES PREFIX "")
  target_link_options(riffforge PRIVATE -static)  # needs nothing installed
elseif(APPLE)
  target_link_libraries(riffforge PRIVATE "-framework CoreFoundation" "-framework CoreAudio" "-framework AudioToolbox")
else()
  # The system's C++ library, as Java has it loaded too: a second one of another version breaks reading numbers.
  target_link_libraries(riffforge PRIVATE pthread dl m)
endif()
