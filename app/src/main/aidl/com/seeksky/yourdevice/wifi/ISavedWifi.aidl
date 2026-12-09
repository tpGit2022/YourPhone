package com.seeksky.yourdevice.wifi;

import android.os.Bundle;

interface ISavedWifi {
    List<Bundle> readNetworks() = 1;
    void destroy() = 16777114;
}
