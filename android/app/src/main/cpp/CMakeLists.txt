# BitChord's native Automix analyser (tempo, key, energy, structure, and the
# spectrogram front ends of the beat and vocal models).
cmake_minimum_required(VERSION 3.22.1)
project(bitchord_analysis LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(bitchord_analysis SHARED
    analyzer/audio_analysis.cpp
    analyzer/tempo_analysis.cpp
    analyzer/resampler.cpp
    analyzer/mel_spectrogram.cpp
    analyzer/vocal_spectrogram.cpp
    jni/analysis_jni.cpp
    jni/mel_jni.cpp
    jni/vocal_jni.cpp)
target_include_directories(bitchord_analysis PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
# No -ffast-math: the analyser is tuned against exact IEEE behaviour.
target_compile_options(bitchord_analysis PRIVATE -O3 -fvisibility=hidden)
find_library(log-lib log)
target_link_libraries(bitchord_analysis ${log-lib})
target_link_options(bitchord_analysis PRIVATE "-Wl,-z,max-page-size=16384")
