cmake_minimum_required(VERSION 3.22.1)
project(karsa_volume_keys C)

add_library(karsa_volume_keys SHARED volume_keys.c power_key.c)
target_compile_options(karsa_volume_keys PRIVATE -Wall -Wextra -Werror)
