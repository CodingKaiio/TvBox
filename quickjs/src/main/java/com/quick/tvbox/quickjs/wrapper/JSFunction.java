package com.quick.tvbox.quickjs.wrapper;

public class JSFunction extends JSObject {

    private final long thisPointer;
    private final int thisPointerTag;

    public JSFunction(QuickJSContext context, long objPointer, long pointer) {
        this(context, pointer, objPointer, 0);
    }

    public JSFunction(QuickJSContext context, long pointer, long thisPointer, int thisPointerTag) {
        super(context, pointer);
        this.thisPointer = thisPointer;
        this.thisPointerTag = thisPointerTag;
    }

    public Object call(Object... args) {
        return getContext().call(this, thisPointer, thisPointerTag, args);
    }

}
