cmake_minimum_required(VERSION 3.22)
project(entrance_node LANGUAGES CXX)

if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "Entrance supports arm64-v8a only")
endif()

add_library(node SHARED IMPORTED)
set_target_properties(node PROPERTIES
    IMPORTED_LOCATION "${NODE_RUNTIME_DIR}/bin/${ANDROID_ABI}/libnode.so"
    INTERFACE_INCLUDE_DIRECTORIES "${NODE_RUNTIME_DIR}/include/node"
)

add_library(entrance_node SHARED node_bridge.cpp)
target_compile_features(entrance_node PRIVATE cxx_std_17)
target_link_libraries(entrance_node PRIVATE node)
