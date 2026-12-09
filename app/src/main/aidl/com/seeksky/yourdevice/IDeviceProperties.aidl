package com.seeksky.yourdevice;

import android.os.Bundle;

interface IDeviceProperties {
    Bundle readProperties() = 1;
    void destroy() = 16777114;
}
