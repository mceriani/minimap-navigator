# Il firmware del chip della radio, l'ESP32-C6: ESP-Hosted di Espressif, solo la parte Bluetooth. Il resto sta nel firmware del P4.
cmake_minimum_required(VERSION 3.16)
include($ENV{IDF_PATH}/tools/cmake/project.cmake)
# Vedi il firmware del display.
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS ${CMAKE_CURRENT_LIST_DIR}/../versione.txt)
file(STRINGS ${CMAKE_CURRENT_LIST_DIR}/../versione.txt PROJECT_VER LIMIT_COUNT 1)
project(minimap-radio)
