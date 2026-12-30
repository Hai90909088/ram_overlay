cmake_minimum_required(VERSION 3.22.1)
project(ramdaemon_native C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

if(NOT DEFINED RAMDAEMON_SRC_DIR)
    get_filename_component(RAMDAEMON_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../src" ABSOLUTE)
endif()

if(NOT DEFINED OUTPUT_JNILIBS_DIR)
    get_filename_component(OUTPUT_JNILIBS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs" ABSOLUTE)
endif()

set(CORE_SOURCES
    "${RAMDAEMON_SRC_DIR}/main.c"
    "${RAMDAEMON_SRC_DIR}/proc_maps.c"
    "${RAMDAEMON_SRC_DIR}/mem_io.c"
    "${RAMDAEMON_SRC_DIR}/mem_pvm.c"
    "${RAMDAEMON_SRC_DIR}/proc_list.c"
    "${RAMDAEMON_SRC_DIR}/scanner.c"
    "${RAMDAEMON_SRC_DIR}/freeze.c"
    "${RAMDAEMON_SRC_DIR}/freeze_sig.c"
    "${RAMDAEMON_SRC_DIR}/watch.c"
    "${RAMDAEMON_SRC_DIR}/daemon_state.c"
    "${RAMDAEMON_SRC_DIR}/daemon.c"
    "${RAMDAEMON_SRC_DIR}/client.c"
    "${RAMDAEMON_SRC_DIR}/speed_ctrl.c"
    "${RAMDAEMON_SRC_DIR}/ptrace_inject.c"
)

add_executable(ramdaemon_exe ${CORE_SOURCES})
target_include_directories(ramdaemon_exe PRIVATE "${RAMDAEMON_SRC_DIR}")
target_compile_options(ramdaemon_exe PRIVATE -O2 -fPIE -pthread -Wall -Wextra)
target_link_options(ramdaemon_exe PRIVATE -pie $<$<NOT:$<CONFIG:Debug>>:-Wl,-s>)
if(ANDROID)
    target_link_libraries(ramdaemon_exe m dl)
else()
    target_link_libraries(ramdaemon_exe m dl pthread)
endif()

set_target_properties(ramdaemon_exe PROPERTIES
    OUTPUT_NAME "sys_sync"
    PREFIX "lib"
    SUFFIX ".so"
    RUNTIME_OUTPUT_DIRECTORY "${OUTPUT_JNILIBS_DIR}/${ANDROID_ABI}"
)

add_library(time_sync SHARED "${RAMDAEMON_SRC_DIR}/speedhack_lib.c")
target_include_directories(time_sync PRIVATE "${RAMDAEMON_SRC_DIR}")
target_compile_options(time_sync PRIVATE -O2 -fPIC -pthread -Wall -Wextra)
target_link_options(time_sync PRIVATE -Wl,-Bsymbolic $<$<NOT:$<CONFIG:Debug>>:-Wl,-s>)
if(ANDROID)
    target_link_libraries(time_sync dl)
else()
    target_link_libraries(time_sync dl pthread)
endif()

set_target_properties(time_sync PROPERTIES
    OUTPUT_NAME "time_sync"
    PREFIX "lib"
    SUFFIX ".so"
    LIBRARY_OUTPUT_DIRECTORY "${OUTPUT_JNILIBS_DIR}/${ANDROID_ABI}"
)

add_library(zygisk_module SHARED
    "${RAMDAEMON_SRC_DIR}/zygisk/main.cpp"
    "${RAMDAEMON_SRC_DIR}/speedhack_lib.c"
)
target_include_directories(zygisk_module PRIVATE
    "${RAMDAEMON_SRC_DIR}"
    "${RAMDAEMON_SRC_DIR}/zygisk"
)
target_compile_options(zygisk_module PRIVATE -O2 -fPIC -pthread -Wall -Wextra)
target_link_options(zygisk_module PRIVATE -Wl,-Bsymbolic $<$<NOT:$<CONFIG:Debug>>:-Wl,-s>)
if(ANDROID)
    target_link_libraries(zygisk_module dl log)
else()
    target_link_libraries(zygisk_module dl pthread log)
endif()

set_target_properties(zygisk_module PROPERTIES
    OUTPUT_NAME "zygisk_module"
    PREFIX "lib"
    SUFFIX ".so"
    LIBRARY_OUTPUT_DIRECTORY "${OUTPUT_JNILIBS_DIR}/${ANDROID_ABI}"
)
