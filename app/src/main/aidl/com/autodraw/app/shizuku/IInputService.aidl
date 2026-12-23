package com.autodraw.app.shizuku;

interface IInputService {
    // Mã 16777114 là mã Shizuku quy định để huỷ UserService.
    void destroy() = 16777114;

    boolean gesture(in float[] xy, long durationMs) = 1;

    oneway void cancel() = 2;
}
