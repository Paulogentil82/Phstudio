cmake_minimum_required(VERSION 3.22)
project(phstudio_jpeg LANGUAGES CXX)
add_library(phstudio_jpeg SHARED streaming_jpeg.cpp jpge/jpge.cpp)
target_compile_features(phstudio_jpeg PRIVATE cxx_std_17)
