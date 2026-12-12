# whisper.cpp's tiny model on the computer, as the app runs it on the phone: see heard.cpp.
cmake_minimum_required(VERSION 3.16)
project(heard CXX C)
# Built into the program, so it still runs from build/syncreplay copied to another checkout, which
# keeps the recordings and what was heard in them: a shared library is looked for where it was built.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../third_party/whisper.cpp whisper)
add_executable(heard heard.cpp)
target_link_libraries(heard PRIVATE whisper)

# The replay uses the same batched scorer as the phone. It can skip free
# transcription, since its line windows are given by the reference timing.
set(APP_CPP "${CMAKE_CURRENT_SOURCE_DIR}/../../app/src/main/cpp")
include("${APP_CPP}/patch.cmake")
include("${APP_CPP}/whisper-scoring.cmake")
set(WHISPER_SOURCE "${CMAKE_CURRENT_SOURCE_DIR}/../../third_party/whisper.cpp/src/whisper.cpp")
set(WHISPER_COPY "${CMAKE_CURRENT_BINARY_DIR}/scoring/whisper.cpp")
crosstune_whisper_scoring("${WHISPER_SOURCE}" "${WHISPER_COPY}")
get_target_property(WHISPER_SOURCES whisper SOURCES)
list(TRANSFORM WHISPER_SOURCES REPLACE "^whisper\\.cpp$" "${WHISPER_COPY}")
set_target_properties(whisper PROPERTIES SOURCES "${WHISPER_SOURCES}")
add_executable(forced-readings forced-readings.cpp)
target_include_directories(forced-readings PRIVATE "${APP_CPP}")
target_link_libraries(forced-readings PRIVATE whisper)
