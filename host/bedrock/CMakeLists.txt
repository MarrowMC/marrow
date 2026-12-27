cmake_minimum_required(VERSION 3.20)
project(marrow_bedrock_host LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Portable C11 Marrow Host Core (zero third-party deps)
add_subdirectory(${CMAKE_CURRENT_LIST_DIR}/../common-c ${CMAKE_CURRENT_BINARY_DIR}/common-c)

add_library(marrow_bedrock_common STATIC
    common/src/image_codec.cpp
    common/src/sig_scanner.cpp
    common/src/hook_engine.cpp
    common/src/block_remapper.cpp
    common/src/engine_chunk_stream.cpp
    common/src/client_atmosphere.cpp
    common/src/engine_block.cpp
    common/src/nbt_codec.cpp
    common/src/jwt_proto.cpp
    common/src/mbpk_loader.cpp
    common/src/agent_http_server.cpp
    common/src/udp_sideband.cpp
    common/src/tier2_bridges.cpp
    common/src/bedrock_host_runtime.cpp
)

target_include_directories(marrow_bedrock_common PUBLIC
    ${CMAKE_CURRENT_LIST_DIR}/common/include
)

target_link_libraries(marrow_bedrock_common PUBLIC marrow_host_core)

if(WIN32)
    target_compile_definitions(marrow_bedrock_common PUBLIC _CRT_SECURE_NO_WARNINGS NOMINMAX WIN32_LEAN_AND_MEAN)
    target_link_libraries(marrow_bedrock_common PUBLIC ws2_32 dbghelp bcrypt)
else()
    target_link_libraries(marrow_bedrock_common PUBLIC dl pthread)
endif()

if(MSVC)
    target_compile_options(marrow_bedrock_common PRIVATE /W4 /WX)
else()
    target_compile_options(marrow_bedrock_common PRIVATE -Wall -Wextra -Werror)
endif()

# Standalone Bedrock Dedicated Server host library (Windows DLL / Linux LD_PRELOAD .so)
add_library(marrow_bedrock_server SHARED
    server/src/bds_platform_spi.cpp
    server/src/bds_dll_main.cpp
)
target_include_directories(marrow_bedrock_server PUBLIC
    ${CMAKE_CURRENT_LIST_DIR}/server/include
)
target_link_libraries(marrow_bedrock_server PRIVATE marrow_bedrock_common)
if(MSVC)
    target_compile_options(marrow_bedrock_server PRIVATE /W4 /WX)
else()
    target_compile_options(marrow_bedrock_server PRIVATE -Wall -Wextra -Werror)
endif()

if(WIN32)
    # Standalone MIT Windows BDS launcher (spawns unmodified bedrock_server.exe suspended, injects DLL, resumes)
    add_executable(marrow_bds_launcher server/src/bds_launcher.cpp)
    target_compile_definitions(marrow_bds_launcher PRIVATE _CRT_SECURE_NO_WARNINGS NOMINMAX WIN32_LEAN_AND_MEAN)
    if(MSVC)
        target_compile_options(marrow_bds_launcher PRIVATE /W4 /WX)
    else()
        target_compile_options(marrow_bds_launcher PRIVATE -Wall -Wextra -Werror)
    endif()
endif()

# Windows GDK Client host library (built when client/ sources are present on Windows)
if(WIN32 AND EXISTS "${CMAKE_CURRENT_LIST_DIR}/client/src/gdk_client_main.cpp")
    add_library(marrow_bedrock_client SHARED
        server/src/bds_platform_spi.cpp
        client/src/overlay_scene.cpp
        client/src/win32_input_bridge.cpp
        client/src/spirv_to_hlsl.cpp
        client/src/d3d12_mrhi_replayer.cpp
        client/src/command_list_tap.cpp
        client/src/game_input_gate.cpp
        client/src/renderdragon_d3d12_hook.cpp
        client/src/miniaudio_bridge.cpp
        client/src/gdk_client_spi.cpp
        client/src/gdk_client_main.cpp
    )
    target_include_directories(marrow_bedrock_client PUBLIC
        ${CMAKE_CURRENT_LIST_DIR}/client/include
        ${CMAKE_CURRENT_LIST_DIR}/server/include
    )
    target_link_libraries(marrow_bedrock_client PRIVATE marrow_bedrock_common d3d12 dxgi dxguid d3dcompiler ole32 gdi32 shell32)
    if(MSVC)
        target_compile_options(marrow_bedrock_client PRIVATE /W4 /WX)
    else()
        target_compile_options(marrow_bedrock_client PRIVATE -Wall -Wextra -Werror)
    endif()

    add_executable(marrow_gdk_launcher
        server/src/bds_platform_spi.cpp
        client/src/overlay_scene.cpp
        client/src/win32_input_bridge.cpp
        client/src/spirv_to_hlsl.cpp
        client/src/d3d12_mrhi_replayer.cpp
        client/src/command_list_tap.cpp
        client/src/game_input_gate.cpp
        client/src/renderdragon_d3d12_hook.cpp
        client/src/miniaudio_bridge.cpp
        client/src/gdk_client_spi.cpp
        client/src/gdk_launcher.cpp
    )
    target_include_directories(marrow_gdk_launcher PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}/client/include
        ${CMAKE_CURRENT_LIST_DIR}/server/include
    )
    target_link_libraries(marrow_gdk_launcher PRIVATE marrow_bedrock_common d3d12 dxgi dxguid d3dcompiler ole32 gdi32 shell32)
    if(MSVC)
        target_compile_options(marrow_gdk_launcher PRIVATE /W4 /WX)
    else()
        target_compile_options(marrow_gdk_launcher PRIVATE -Wall -Wextra -Werror)
    endif()
endif()

enable_testing()
add_executable(BedrockHostIntegrationTest
    tests/BedrockHostIntegrationTest.cpp
    server/src/bds_platform_spi.cpp
)
target_include_directories(BedrockHostIntegrationTest PRIVATE
    ${CMAKE_CURRENT_LIST_DIR}/server/include
)
target_link_libraries(BedrockHostIntegrationTest PRIVATE marrow_bedrock_common)
if(MSVC)
    target_compile_options(BedrockHostIntegrationTest PRIVATE /W4 /WX)
else()
    target_compile_options(BedrockHostIntegrationTest PRIVATE -Wall -Wextra -Werror)
endif()
add_test(NAME BedrockHostIntegrationTest COMMAND BedrockHostIntegrationTest)

if(WIN32 AND EXISTS "${CMAKE_CURRENT_LIST_DIR}/tests/BedrockClientWarpTest.cpp")
    add_executable(BedrockClientWarpTest
        tests/BedrockClientWarpTest.cpp
        server/src/bds_platform_spi.cpp
        client/src/overlay_scene.cpp
        client/src/win32_input_bridge.cpp
        client/src/spirv_to_hlsl.cpp
        client/src/d3d12_mrhi_replayer.cpp
        client/src/command_list_tap.cpp
        client/src/game_input_gate.cpp
        client/src/renderdragon_d3d12_hook.cpp
        client/src/miniaudio_bridge.cpp
        client/src/gdk_client_spi.cpp
    )
    target_include_directories(BedrockClientWarpTest PRIVATE
        ${CMAKE_CURRENT_LIST_DIR}/client/include
        ${CMAKE_CURRENT_LIST_DIR}/server/include
    )
    target_link_libraries(BedrockClientWarpTest PRIVATE marrow_bedrock_common d3d12 dxgi dxguid d3dcompiler ole32 gdi32 shell32)
    if(MSVC)
        target_compile_options(BedrockClientWarpTest PRIVATE /W4 /WX)
    else()
        target_compile_options(BedrockClientWarpTest PRIVATE -Wall -Wextra -Werror)
    endif()
    add_test(NAME BedrockClientWarpTest COMMAND BedrockClientWarpTest)
endif()

# Standalone MIT Bedrock Signature-Drift Auditor CLI (`marrow_sig_audit`)
add_executable(marrow_sig_audit
    tools/sig_audit.cpp
    common/src/sig_scanner.cpp
)
target_include_directories(marrow_sig_audit PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/common/include
)
if(MSVC)
    target_compile_options(marrow_sig_audit PRIVATE /W4 /WX)
else()
    target_compile_options(marrow_sig_audit PRIVATE -Wall -Wextra -Werror)
endif()
