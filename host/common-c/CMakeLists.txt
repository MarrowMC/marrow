cmake_minimum_required(VERSION 3.20)
project(marrow_host_core LANGUAGES C CXX)

add_library(marrow_host_core STATIC
    src/marrow_loader.c
    src/marrow_ring.c
    src/marrow_frame.c
    src/marrow_chunk_ingest.c
    src/marrow_mcnt_reader.c
    src/marrow_mrhi_reader.c
    src/marrow_sync_router.c
    src/marrow_agent_http.c
)

target_include_directories(marrow_host_core PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/include"
)

target_compile_features(marrow_host_core PUBLIC c_std_11)

if(UNIX AND NOT APPLE)
    target_link_libraries(marrow_host_core PUBLIC dl)
endif()

if(MSVC)
    target_compile_options(marrow_host_core PRIVATE /W4 /WX /experimental:c11atomics)
else()
    target_compile_options(marrow_host_core PRIVATE -Wall -Wextra -Werror)
endif()

option(MARROW_HOST_CORE_BUILD_TESTS "Build CrossLangWireTest C++20 verification binary" ON)
if(MARROW_HOST_CORE_BUILD_TESTS)
    add_executable(marrow_cross_lang_wire_test tests/CrossLangWireTest.cpp)
    target_link_libraries(marrow_cross_lang_wire_test PRIVATE marrow_host_core)
    target_compile_features(marrow_cross_lang_wire_test PRIVATE cxx_std_20)
    if(MSVC)
        target_compile_options(marrow_cross_lang_wire_test PRIVATE /W4 /WX)
    else()
        target_compile_options(marrow_cross_lang_wire_test PRIVATE -Wall -Wextra -Werror)
    endif()
endif()
