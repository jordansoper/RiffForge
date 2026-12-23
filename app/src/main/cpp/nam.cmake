# Neural Amp Modeler as a static library, shared by the app and the host tests.
set(NAM_ROOT ${CMAKE_CURRENT_LIST_DIR}/third_party)
file(GLOB_RECURSE NAM_SOURCES CONFIGURE_DEPENDS ${NAM_ROOT}/nam/NAM/*.cpp)

# Architectures register themselves from static initialisers that nothing references, so an
# ordinary static library would lose them at link time. An object library keeps every file.
function(add_nam name)
  add_library(${name} OBJECT ${NAM_SOURCES})
  target_include_directories(${name} SYSTEM PUBLIC ${NAM_ROOT}/nam ${NAM_ROOT}/nam/NAM ${NAM_ROOT}/eigen ${NAM_ROOT}/nlohmann)
  target_compile_definitions(${name} PUBLIC NAM_SAMPLE_FLOAT NAM_ENABLE_A2_FAST)
  target_compile_options(${name} PRIVATE -O3 -fno-math-errno -w)
  set_target_properties(${name} PROPERTIES POSITION_INDEPENDENT_CODE ON)
endfunction()
