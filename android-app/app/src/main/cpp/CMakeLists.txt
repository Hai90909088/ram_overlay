cmake_minimum_required(VERSION 3.22.1)
project(ramdaemon_native C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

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
target_link_options(ramdaemon_exe PRIVATE -pie)
if(ANDROID)
    target_link_libraries(ramdaemon_exe m dl)
else()
    target_link_libraries(ramdaemon_exe m dl pthread)
endif()

set_target_properties(ramdaemon_exe PROPERTIES
    OUTPUT_NAME "ramdaemon"
    PREFIX "lib"
    SUFFIX ".so"
    RUNTIME_OUTPUT_DIRECTORY "${OUTPUT_JNILIBS_DIR}/${ANDROID_ABI}"
)

add_library(speedhack SHARED "${RAMDAEMON_SRC_DIR}/speedhack_lib.c")
target_include_directories(speedhack PRIVATE "${RAMDAEMON_SRC_DIR}")
target_compile_options(speedhack PRIVATE -O2 -fPIC -pthread -Wall -Wextra)
target_link_options(speedhack PRIVATE -Wl,-Bsymbolic)
if(ANDROID)
    target_link_libraries(speedhack dl)
else()
    target_link_libraries(speedhack dl pthread)
endif()

set_target_properties(speedhack PROPERTIES
    OUTPUT_NAME "speedhack"
    PREFIX "lib"
    SUFFIX ".so"
    LIBRARY_OUTPUT_DIRECTORY "${OUTPUT_JNILIBS_DIR}/${ANDROID_ABI}"
)
