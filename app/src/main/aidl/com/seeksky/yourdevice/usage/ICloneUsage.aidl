package com.seeksky.yourdevice.usage;

import android.os.Bundle;

interface ICloneUsage {
    Bundle queryEvents(int userId, long start, long end) = 1;
    void destroy() = 16777114;
}
