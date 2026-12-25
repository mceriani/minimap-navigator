file(GLOB sources ${CMAKE_CURRENT_LIST_DIR}/src/*.cpp)
idf_component_register(SRCS ${sources} INCLUDE_DIRS include)
# È qui che si passa quasi tutto il tempo.
target_compile_options(${COMPONENT_LIB} PRIVATE -O3 -ffast-math -fno-finite-math-only -Wall -Wextra)
