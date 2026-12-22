LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := truehue
LOCAL_SRC_FILES := color.cpp alignment.cpp
# Match Java float operations, including rounding between a multiply and an add.
LOCAL_CPPFLAGS := -std=c++17 -O3 -ffp-contract=off -fno-fast-math -Wall -Wextra
include $(BUILD_SHARED_LIBRARY)
