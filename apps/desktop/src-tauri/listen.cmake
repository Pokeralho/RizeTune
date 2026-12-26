# Included by CMake when whisper.cpp is built (see .cargo/config.toml). The Rust build hands MSVC its own flags without
# any optimisation, which makes listening ten times slower. AVX2 is checked at run time (src/listen.rs) before any of it runs.
if(MSVC)
  add_compile_options($<$<COMPILE_LANGUAGE:C,CXX>:/O2> $<$<COMPILE_LANGUAGE:C,CXX>:/DNDEBUG>)
endif()
if(CMAKE_SYSTEM_PROCESSOR MATCHES "AMD64|x86_64|amd64")
  foreach(o AVX AVX2 FMA F16C BMI2)
    set(GGML_${o} ON CACHE BOOL "" FORCE)
  endforeach()
endif()
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
