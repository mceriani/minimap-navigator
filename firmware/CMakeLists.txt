# Il firmware del display. Vedi LEGGIMI.md per compilarlo.
cmake_minimum_required(VERSION 3.16)
include($ENV{IDF_PATH}/tools/cmake/project.cmake)
# Solo quello che serve: gli altri componenti non si compilano nemmeno.
idf_build_set_property(MINIMAL_BUILD ON)
file(STRINGS ${CMAKE_CURRENT_LIST_DIR}/versione.txt PROJECT_VER LIMIT_COUNT 1)
project(minimap-display)
