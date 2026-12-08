package com.seeksky.yourdevice.gestures;

interface IGestureInput {
    void perform(int action, int x, int y, int endX, int endY, int milliseconds) = 1;
    void cancelGesture() = 2;
    void destroy() = 16777114;
}
