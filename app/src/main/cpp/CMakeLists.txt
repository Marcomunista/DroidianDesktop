cmake_minimum_required(VERSION 3.22.1)
project(droidian_pty C)

add_library(pty SHARED pty.c lorie_env.c)
find_library(android-lib android)
target_link_libraries(pty ${android-lib})

target_link_options(pty PRIVATE "-Wl,-z,max-page-size=16384")
