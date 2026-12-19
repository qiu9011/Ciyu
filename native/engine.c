// One QuickJS-ng runtime per invocation. No std/os modules or filesystem loader.
#include <jni.h>
#include <time.h>
#include <string.h>
#include "quickjs.h"

typedef struct {
    JNIEnv *env;
    jobject host;
    jmethodID call, module;
    int64_t wall, cpu;
    int stopped;
} Run;

static int64_t millis(clockid_t id) {
    struct timespec t;
    clock_gettime(id, &t);
    return t.tv_sec * 1000LL + t.tv_nsec / 1000000;
}
static int interrupt(JSContext *ctx, void *ptr) {
    Run *r = ptr;
    if (millis(CLOCK_MONOTONIC) > r->wall || millis(CLOCK_THREAD_CPUTIME_ID) > r->cpu)
        r->stopped = 1;
    return r->stopped;
}
static jstring string(JSContext *ctx, JSValue v, size_t limit) {
    if (!JS_IsString(v)) return NULL;
    Run *r = JS_GetContextOpaque(ctx);
    size_t n;
    const uint16_t *s = JS_ToCStringLenUTF16(ctx, &n, v);
    if (!s) return NULL;
    jstring result = n <= limit ? (*r->env)->NewString(r->env, s, n) : NULL;
    JS_FreeCStringUTF16(ctx, s);
    return result;
}
static JSValue bridge(JSContext *ctx, JSValue self, int argc, JSValue *argv) {
    Run *r = JS_GetContextOpaque(ctx);
    JNIEnv *e = r->env;
    if (argc != 1 || interrupt(ctx, r)) return JS_ThrowTypeError(ctx, "invalid call");
    jstring arg = string(ctx, argv[0], 1024 * 1024);
    if (!arg) return JS_ThrowTypeError(ctx, "invalid argument");
    jstring result = (*e)->CallObjectMethod(e, r->host, r->call, arg);
    (*e)->DeleteLocalRef(e, arg);
    if ((*e)->ExceptionCheck(e)) {
        (*e)->ExceptionClear(e);
        return JS_ThrowInternalError(ctx, "host failure");
    }
    if (!result) return JS_ThrowTypeError(ctx, "unsupported operation");
    const jchar *chars = (*e)->GetStringChars(e, result, NULL);
    if (!chars) { (*e)->ExceptionClear(e); return JS_ThrowOutOfMemory(ctx); }
    JSValue v = JS_NewStringUTF16(ctx, chars, (*e)->GetStringLength(e, result));
    (*e)->ReleaseStringChars(e, result, chars);
    (*e)->DeleteLocalRef(e, result);
    return v;
}

// Byte arrays have an extra NUL for JS_Eval. The length is otherwise explicit.
static JSValue eval(JSContext *ctx, jbyteArray data, const char *name, int flags) {
    Run *r = JS_GetContextOpaque(ctx);
    JNIEnv *e = r->env;
    if (!data || interrupt(ctx, r)) return JS_ThrowReferenceError(ctx, "missing script");
    jsize n = (*e)->GetArrayLength(e, data);
    jbyte *buf = (*e)->GetByteArrayElements(e, data, NULL);
    if (!buf) { (*e)->ExceptionClear(e); return JS_ThrowOutOfMemory(ctx); }
    JSValue v = n && buf[n-1] == 0 ? JS_Eval(ctx, (char *)buf, n-1, name, flags) : JS_EXCEPTION;
    (*e)->ReleaseByteArrayElements(e, data, buf, JNI_ABORT);
    return v;
}
static JSModuleDef *load(JSContext *ctx, const char *name, void *ptr) {
    Run *r = ptr;
    JNIEnv *e = r->env;
    if (strlen(name) > 240 || strspn(name, "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_./-") != strlen(name)) {
        JS_ThrowReferenceError(ctx, "invalid module");
        return NULL;
    }
    jstring path = (*e)->NewStringUTF(e, name);
    jbyteArray bytes = (*e)->CallObjectMethod(e, r->host, r->module, path);
    (*e)->DeleteLocalRef(e, path);
    if ((*e)->ExceptionCheck(e)) {
        (*e)->ExceptionClear(e);
        JS_ThrowReferenceError(ctx, "module unavailable");
        return NULL;
    }
    JSValue v = eval(ctx, bytes, name, JS_EVAL_TYPE_MODULE | JS_EVAL_FLAG_COMPILE_ONLY);
    (*e)->DeleteLocalRef(e, bytes);
    if (JS_IsException(v)) return NULL;
    JSModuleDef *m = JS_VALUE_GET_PTR(v);
    JS_FreeValue(ctx, v);
    return m;
}
JNIEXPORT jstring JNICALL
Java_io_github_qiu9011_ciyu_search_PluginEngine_execute(
    JNIEnv *e, jobject host, jbyteArray setup, jbyteArray program, jboolean module) {
    jclass cls = (*e)->GetObjectClass(e, host);
    Run run = { e, host,
        (*e)->GetMethodID(e, cls, "call", "(Ljava/lang/String;)Ljava/lang/String;"),
        (*e)->GetMethodID(e, cls, "module", "(Ljava/lang/String;)[B"),
        millis(CLOCK_MONOTONIC) + 15000, millis(CLOCK_THREAD_CPUTIME_ID) + 1500, 0 };
    if (!run.call || !run.module) return NULL;
    JSRuntime *rt = JS_NewRuntime();
    if (!rt) return NULL;
    JS_SetMemoryLimit(rt, 24 * 1024 * 1024);
    JS_SetMaxStackSize(rt, 384 * 1024);
    JS_SetCanBlock(rt, false);
    JS_SetInterruptHandler(rt, interrupt, &run);
    JS_SetModuleLoaderFunc(rt, NULL, load, &run);
    JSContext *ctx = JS_NewContext(rt);
    jstring answer = NULL;
    if (ctx) {
        JS_SetContextOpaque(ctx, &run);
        JSValue global = JS_GetGlobalObject(ctx);
        JS_SetPropertyStr(ctx, global, "__call", JS_NewCFunction(ctx, bridge, "__call", 1));
        JSValue v = eval(ctx, setup, "platform.js", JS_EVAL_TYPE_GLOBAL);
        if (!JS_IsException(v)) {
            JS_FreeValue(ctx, v);
            v = eval(ctx, program, "runner.js", module ? JS_EVAL_TYPE_MODULE : JS_EVAL_TYPE_GLOBAL);
            JSContext *job;
            int status = 0;
            while (!JS_IsException(v) && !interrupt(ctx, &run) && (status = JS_ExecutePendingJob(rt, &job)) > 0) {}
            if (!run.stopped && status >= 0 && !JS_IsException(v) && JS_PromiseState(ctx, v) != JS_PROMISE_REJECTED) {
                JSValue value = JS_GetPropertyStr(ctx, global, "__output");
                answer = string(ctx, value, 1024 * 1024);
                JS_FreeValue(ctx, value);
            }
        }
        JS_FreeValue(ctx, v);
        JS_FreeValue(ctx, global);
        JS_FreeContext(ctx);
    }
    JS_FreeRuntime(rt);
    return run.stopped ? (*e)->NewStringUTF(e, "!timeout") : answer;
}
