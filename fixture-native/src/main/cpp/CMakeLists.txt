cmake_minimum_required(VERSION 3.22.1)
project(rifling_fixture_native LANGUAGES C)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_C_STANDARD 11)

# No external dependencies, no FetchContent: this library exists only as a known-shape ELF fixture (exports,
# symbols, ABI) for a future collector test (P5.1/P3.2), not as functioning inference or capture code.
add_library(rifling_fixture SHARED fixture.c)
