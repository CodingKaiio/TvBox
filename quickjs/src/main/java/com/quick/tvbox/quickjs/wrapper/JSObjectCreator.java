package com.quick.tvbox.quickjs.wrapper;

public interface JSObjectCreator {
    JSObject newObject(QuickJSContext context, long pointer);

    JSArray newArray(QuickJSContext context, long pointer);

    JSFunction newFunction(QuickJSContext context, long pointer, long thisPointer, int thisPointerTag);
}
