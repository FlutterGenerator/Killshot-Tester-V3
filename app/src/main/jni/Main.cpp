#include <atomic>
#include <string>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cerrno>
#include <stdint.h>
#include <pthread.h>
#include <unistd.h>
#include <jni.h>
#include "Includes/Logger.h"
#include "Includes/obfuscate.h"
#include "Includes/Utils.h"
#include "KittyMemory/MemoryPatch.h"

#if defined(__aarch64__)
#include "And64InlineHook/And64InlineHook.hpp"
#else
#include "Substrate/SubstrateHook.h"
#endif

#include "Menu.h"

//Offset tester. Everything is typed in the menu at runtime.
//Offsets are different for every ABI of a library.

//---------------- Feature numbers (same as in getFeatureList) ----------------
enum {
    PATCH_OFFSET = 10, PATCH_HEX, PATCH_ENABLE, LIB_NAME, LIB_SET,
    HOOK_TYPE = 20, HOOK_OFFSET, HOOK_VALUE, HOOK_ENABLE,
    CALLVOID_TYPE, CALLVOID_OFFSET, CALLVOID_ENABLE,
    VOID_TYPE = 30, VOID_OFFSET, VOID_VALUE, VOID_UPDATE, VOID_ENABLE,
    FIELD_TYPE = 40, FIELD_OFFSET, FIELD_VALUE, FIELD_UPDATE, FIELD_ENABLE
};

enum ValueType { TYPE_OFF = 0, TYPE_BOOL, TYPE_INT, TYPE_FLOAT, TYPE_VOIDSKIP };

struct Value {
    bool b;
    int i;
    float f;
};

//What the user typed in one tab
struct Inputs {
    int type = TYPE_OFF;
    std::string offset, value, update;
};

static std::string targetLib = "libil2cpp.so";
static std::string pendingLib;

//---------------- Input parsing ----------------
static bool parseHex(const std::string &text, uintptr_t &out) {
    const char *s = text.c_str();
    while (*s == ' ') s++;
    if (*s == '\0' || *s == '-') return false;
    char *end = nullptr;
    errno = 0;
    unsigned long long v = strtoull(s, &end, 16);
    if (end == s || errno != 0) return false;
    while (*end == ' ') end++;
    if (*end != '\0' || v == 0 || v > (unsigned long long) UINTPTR_MAX) return false;
    out = (uintptr_t) v;
    return true;
}

static bool parseValue(int type, const std::string &text, Value &out) {
    const char *s = text.c_str();
    char *end = nullptr;
    errno = 0;
    if (type == TYPE_BOOL) {
        if (text == "1" || text == "true" || text == "True") out.b = true;
        else if (text == "0" || text == "false" || text == "False") out.b = false;
        else return false;
        return true;
    }
    if (type == TYPE_INT) {
        bool isHex = text.find("0x") != std::string::npos || text.find("0X") != std::string::npos;
        long long v = strtoll(s, &end, isHex ? 16 : 10);
        if (end == s || *end != '\0' || errno != 0 || v < INT32_MIN || v > INT32_MAX) return false;
        out.i = (int) v;
        return true;
    }
    if (type == TYPE_FLOAT) {
        out.f = strtof(s, &end);
        return end != s && *end == '\0' && errno == 0;
    }
    return false;
}

//---------------- Library and address checks ----------------
//Finds targetLib in /proc/self/maps and checks that [offset, offset + size) is executable code.
//This protects from crashes caused by a wrong offset
static const char *resolveCode(const std::string &offsetText, size_t size, uintptr_t &address) {
    uintptr_t offset;
    if (!parseHex(offsetText, offset)) return "Wrong offset";

    FILE *fp = fopen("/proc/self/maps", "rt");
    if (fp == nullptr) return "Can't read memory maps";

    char line[1024];
    uintptr_t base = 0;
    bool found = false;
    while (fgets(line, sizeof(line), fp)) {
        unsigned long long start, end;
        char perms[5] = {0};
        char path[768] = {0};
        if (sscanf(line, "%llx-%llx %4s %*s %*s %*s %767s", &start, &end, perms, path) < 4) continue;
        const char *name = strrchr(path, '/');
        name = name ? name + 1 : path;
        if (targetLib != name) continue;

        if (base == 0) base = (uintptr_t) start;
        //"& ~1" because a Thumb address has the lowest bit set
        uintptr_t target = (base + offset) & ~(uintptr_t) 1;
        if (perms[2] == 'x' && target >= start && target < end && size <= end - target) {
            address = base + offset;
            found = true;
            break;
        }
    }
    fclose(fp);
    if (base == 0) return "Target lib is not loaded";
    return found ? nullptr : "Offset is outside of the lib code";
}

static bool installHook(uintptr_t address, void *replacement, void **original) {
    *original = nullptr;
#if defined(__aarch64__)
    A64HookFunction((void *) address, replacement, original);
#else
    MSHookFunction((void *) address, replacement, original);
#endif
    return *original != nullptr;
}

//---------------- Hooked addresses (a hook can't be removed, only turned off) ----------------
static const int MAX_HOOKS = 8;
static const int MAX_UPDATES = 4;
static const size_t HOOK_BYTES = 32; //bytes that a hook may overwrite

//---------------- Hooking tab: replace the returned value ----------------
struct ReturnHook {
    uintptr_t address = 0;
    int type = TYPE_OFF;
    Value value = {false, 0, 0.0f};
    std::atomic<bool> enabled{false};
    void *original = nullptr;
};

static ReturnHook returnHooks[MAX_HOOKS];

//Four pointer arguments are passed through to the original function
template<int N>
static bool boolHook(void *a, void *b, void *c, void *d) {
    ReturnHook &h = returnHooks[N];
    if (h.enabled.load()) return h.value.b;
    return ((bool (*)(void *, void *, void *, void *)) h.original)(a, b, c, d);
}

template<int N>
static int intHook(void *a, void *b, void *c, void *d) {
    ReturnHook &h = returnHooks[N];
    if (h.enabled.load()) return h.value.i;
    return ((int (*)(void *, void *, void *, void *)) h.original)(a, b, c, d);
}

template<int N>
static float floatHook(void *a, void *b, void *c, void *d) {
    ReturnHook &h = returnHooks[N];
    if (h.enabled.load()) return h.value.f;
    return ((float (*)(void *, void *, void *, void *)) h.original)(a, b, c, d);
}

//Call Void: while enabled the void function does nothing, otherwise the original runs
template<int N>
static void voidHook(void *a, void *b, void *c, void *d) {
    ReturnHook &h = returnHooks[N];
    if (h.enabled.load()) return;
    ((void (*)(void *, void *, void *, void *)) h.original)(a, b, c, d);
}

#define SLOTS8(fn) {(void *) fn<0>, (void *) fn<1>, (void *) fn<2>, (void *) fn<3>, \
                    (void *) fn<4>, (void *) fn<5>, (void *) fn<6>, (void *) fn<7>}
static void *const boolHooks[MAX_HOOKS] = SLOTS8(boolHook);
static void *const intHooks[MAX_HOOKS] = SLOTS8(intHook);
static void *const floatHooks[MAX_HOOKS] = SLOTS8(floatHook);
static void *const voidHooks[MAX_HOOKS] = SLOTS8(voidHook);

//---------------- Void and Field tabs: work inside Update(instance) ----------------
struct UpdateHook {
    uintptr_t address = 0;
    void *original = nullptr;
};

static UpdateHook updateHooks[MAX_UPDATES];

struct VoidAction {
    std::atomic<int> slot{-1}; //-1 = off
    int type = TYPE_OFF;
    Value value = {false, 0, 0.0f};
    uintptr_t function = 0;
} voidAction;

struct FieldAction {
    std::atomic<int> slot{-1}; //-1 = off
    int type = TYPE_OFF;
    Value value = {false, 0, 0.0f};
    uintptr_t offset = 0;
} fieldAction;

static void runActions(int slot, void *instance) {
    if (instance == nullptr) return;

    if (voidAction.slot.load() == slot) {
        //il2cpp method: (instance, value, MethodInfo*)
        void *fn = (void *) voidAction.function;
        if (voidAction.type == TYPE_BOOL)
            ((void (*)(void *, bool, void *)) fn)(instance, voidAction.value.b, nullptr);
        else if (voidAction.type == TYPE_INT)
            ((void (*)(void *, int, void *)) fn)(instance, voidAction.value.i, nullptr);
        else if (voidAction.type == TYPE_FLOAT)
            ((void (*)(void *, float, void *)) fn)(instance, voidAction.value.f, nullptr);
    }

    if (fieldAction.slot.load() == slot) {
        void *field = (char *) instance + fieldAction.offset;
        if (fieldAction.type == TYPE_BOOL) memcpy(field, &fieldAction.value.b, sizeof(bool));
        else if (fieldAction.type == TYPE_INT) memcpy(field, &fieldAction.value.i, sizeof(int));
        else if (fieldAction.type == TYPE_FLOAT) memcpy(field, &fieldAction.value.f, sizeof(float));
    }
}

template<int N>
static void updateHook(void *instance, void *b, void *c, void *d) {
    runActions(N, instance);
    ((void (*)(void *, void *, void *, void *)) updateHooks[N].original)(instance, b, c, d);
}

static void *const updateReplacements[MAX_UPDATES] = {
        (void *) updateHook<0>, (void *) updateHook<1>, (void *) updateHook<2>, (void *) updateHook<3>};

static bool overlapsHook(uintptr_t address, size_t size) {
    for (const ReturnHook &h : returnHooks)
        if (h.address != 0 && address < h.address + HOOK_BYTES && h.address < address + size) return true;
    for (const UpdateHook &h : updateHooks)
        if (h.address != 0 && address < h.address + HOOK_BYTES && h.address < address + size) return true;
    return false;
}

//---------------- Patching tab ----------------
static MemoryPatch activePatch;
static bool patchActive = false;
static uintptr_t patchAddress = 0;
static size_t patchSize = 0;
static std::string patchOffsetText, patchHexText;

static const char *enablePatch() {
    if (patchActive) return "Patch is already enabled";

    std::string hex;
    for (char c : patchHexText)
        if (c != ' ') hex += c;
    if (hex.empty() || hex.size() % 2 != 0 ||
        hex.find_first_not_of("0123456789abcdefABCDEF") != std::string::npos)
        return "Wrong hex";

    uintptr_t address;
    const char *error = resolveCode(patchOffsetText, hex.size() / 2, address);
    if (error) return error;
    if (overlapsHook(address, hex.size() / 2)) return "This address is already hooked";

    address &= ~(uintptr_t) 1; //a patch needs the real address, not the Thumb one
    activePatch = MemoryPatch::createWithHex(address, hex);
    if (!activePatch.isValid() || !activePatch.Modify()) return "Patch failed";

    patchAddress = address;
    patchSize = hex.size() / 2;
    __builtin___clear_cache((char *) patchAddress, (char *) patchAddress + patchSize);
    patchActive = true;
    return nullptr;
}

static const char *disablePatch() {
    if (!activePatch.Restore()) return "Restore failed";
    __builtin___clear_cache((char *) patchAddress, (char *) patchAddress + patchSize);
    patchActive = false;
    return nullptr;
}

static bool overlapsPatch(uintptr_t address) {
    return patchActive && address < patchAddress + patchSize && patchAddress < address + HOOK_BYTES;
}

//---------------- Enable functions ----------------
static Inputs hookInput, voidInput, fieldInput;

static const char *enableReturnHook() {
    if (hookInput.type == TYPE_OFF) return "Select the hook type";
    Value value = {false, 0, 0.0f};
    if (!parseValue(hookInput.type, hookInput.value, value)) return "Wrong value";
    uintptr_t address;
    const char *error = resolveCode(hookInput.offset, 4, address);
    if (error) return error;

    int free = -1;
    for (int n = 0; n < MAX_HOOKS; n++) {
        ReturnHook &h = returnHooks[n];
        if (h.address == address) {
            if (h.type != hookInput.type) return "Restart the app to change the type of this hook";
            h.enabled.store(false);
            h.value = value;
            h.enabled.store(true);
            return nullptr;
        }
        if (h.address == 0 && free < 0) free = n;
    }
    if (free < 0) return "No free hook slots, restart the app";
    if (overlapsPatch(address) || overlapsHook(address, HOOK_BYTES))
        return "This address is already patched or hooked";

    ReturnHook &h = returnHooks[free];
    h.type = hookInput.type;
    h.value = value;
    h.enabled.store(false);
    void *replacement = h.type == TYPE_BOOL ? boolHooks[free]
                      : h.type == TYPE_INT ? intHooks[free] : floatHooks[free];
    if (!installHook(address, replacement, &h.original)) return "Hook failed";
    h.address = address;
    h.enabled.store(true);
    return nullptr;
}

//Call Void tab
static bool callVoidSelected = false;
static std::string callVoidOffset;
static bool callVoidOn = false;

static void disableCallVoid() {
    for (ReturnHook &h : returnHooks)
        if (h.type == TYPE_VOIDSKIP) h.enabled.store(false);
    callVoidOn = false;
}

static const char *enableCallVoid() {
    if (!callVoidSelected) return "Select Call Void";
    uintptr_t address;
    const char *error = resolveCode(callVoidOffset, 4, address);
    if (error) return error;

    disableCallVoid();
    int free = -1;
    for (int n = 0; n < MAX_HOOKS; n++) {
        ReturnHook &h = returnHooks[n];
        if (h.address == address) {
            if (h.type != TYPE_VOIDSKIP) return "This address is already used by a Hooking tab hook";
            h.enabled.store(true);
            callVoidOn = true;
            return nullptr;
        }
        if (h.address == 0 && free < 0) free = n;
    }
    if (free < 0) return "No free hook slots, restart the app";
    if (overlapsPatch(address) || overlapsHook(address, HOOK_BYTES))
        return "This address is already patched or hooked";

    ReturnHook &h = returnHooks[free];
    h.type = TYPE_VOIDSKIP;
    h.enabled.store(false);
    if (!installHook(address, voidHooks[free], &h.original)) return "Hook failed";
    h.address = address;
    h.enabled.store(true);
    callVoidOn = true;
    return nullptr;
}

//Returns the slot of the Update hook, creating it if needed
static const char *getUpdateSlot(const std::string &offsetText, int &slot) {
    uintptr_t address;
    const char *error = resolveCode(offsetText, 4, address);
    if (error) return "Wrong Update offset or lib is not loaded";

    int free = -1;
    for (int n = 0; n < MAX_UPDATES; n++) {
        if (updateHooks[n].address == address) {
            slot = n;
            return nullptr;
        }
        if (updateHooks[n].address == 0 && free < 0) free = n;
    }
    if (free < 0) return "No free Update slots, restart the app";
    if (overlapsPatch(address) || overlapsHook(address, HOOK_BYTES))
        return "Update address is already patched or hooked";
    if (!installHook(address, updateReplacements[free], &updateHooks[free].original))
        return "Update hook failed";
    updateHooks[free].address = address;
    slot = free;
    return nullptr;
}

static const char *enableVoid() {
    if (voidInput.type == TYPE_OFF) return "Select the void type";
    Value value = {false, 0, 0.0f};
    if (!parseValue(voidInput.type, voidInput.value, value)) return "Wrong value";
    uintptr_t function;
    const char *error = resolveCode(voidInput.offset, 4, function);
    if (error) return error;
    int slot;
    error = getUpdateSlot(voidInput.update, slot);
    if (error) return error;

    voidAction.slot.store(-1);
    voidAction.type = voidInput.type;
    voidAction.value = value;
    voidAction.function = function;
    voidAction.slot.store(slot);
    return nullptr;
}

static const char *enableField() {
    if (fieldInput.type == TYPE_OFF) return "Select the field type";
    Value value = {false, 0, 0.0f};
    if (!parseValue(fieldInput.type, fieldInput.value, value)) return "Wrong value";
    uintptr_t offset;
    if (!parseHex(fieldInput.offset, offset) || offset > 0xFFFFF) return "Wrong field offset";
    int slot;
    const char *error = getUpdateSlot(fieldInput.update, slot);
    if (error) return error;

    fieldAction.slot.store(-1);
    fieldAction.type = fieldInput.type;
    fieldAction.value = value;
    fieldAction.offset = offset;
    fieldAction.slot.store(slot);
    return nullptr;
}

static std::string toString(JNIEnv *env, jstring str) {
    if (str == nullptr) return "";
    const char *chars = env->GetStringUTFChars(str, nullptr);
    if (chars == nullptr) return "";
    std::string result = chars;
    env->ReleaseStringUTFChars(str, chars);
    return result;
}

static void showMessage(JNIEnv *env, jobject context, const char *text) {
    MakeToast(env, context, text, Toast::LENGTH_SHORT);
}

//JNI calls
extern "C" {

JNIEXPORT jobjectArray JNICALL
Java_Killshot_Tester_launcher_FloatingModMenuService_getFeatureList(JNIEnv *env, jobject context) {
    MakeToast(env, context, OBFUSCATE("Modded by Gamer Killshot"), Toast::LENGTH_LONG);

    //Tabs: no suffix = Patching, 2 = Hooking, 3 = Void, 4 = Field
    const char *features[] = {
            //Patching
            OBFUSCATE("Category_Offset patching"),
            OBFUSCATE("10_InputText_Input Offset"),
            OBFUSCATE("11_InputText_Input Hex"),
            OBFUSCATE("12_Toggle_Patch Enable"),
            OBFUSCATE("Collapse_Target lib"),
            OBFUSCATE("13_CollapseAdd_InputText_Input Lib Name"),
            OBFUSCATE("14_CollapseAdd_Button_Set Lib"),

            //Hooking
            OBFUSCATE("Category2_Offset hooking"),
            OBFUSCATE("20_RadioButton2_Hook_OFF,Hook Bool,Hook Int,Hook Float"),
            OBFUSCATE("21_InputText2_Enter Offset To Hook"),
            OBFUSCATE("22_InputText2_Enter Value To Hook"),
            OBFUSCATE("23_Toggle2_Hook Enable"),
            OBFUSCATE("Category2_Call Void"),
            OBFUSCATE("RichWebView2_<html><body style='margin:0'>"
                      "<marquee style='color:blue; font-weight:bold;' scrollamount='5'>"
                      "Another easier way to hook offset"
                      "</marquee></body></html>"),
            OBFUSCATE("24_RadioButton2_Hook_OFF,Call Void"),
            OBFUSCATE("25_InputText2_Enter Offset To Call Void"),
            OBFUSCATE("26_Toggle2_Hook Enable"),
            
            //Void
            OBFUSCATE("Category3_Void hooking"),
            OBFUSCATE("30_RadioButton3_Hook_OFF,Void (bool value),Void (int Value),Void (float Value)"),
            OBFUSCATE("31_InputText3_Enter Offset To Hook"),
            OBFUSCATE("32_InputText3_Enter Value To Hook"),
            OBFUSCATE("33_InputText3_Enter Update Offset"),
            OBFUSCATE("34_Toggle3_Hook Enable"),
            
            //Field
            OBFUSCATE("Category4_Field offset hooking"),
            OBFUSCATE("40_RadioButton4_Hook_OFF,bool,int,float"),
            OBFUSCATE("41_InputText4_Enter Field Offset To Hook"),
            OBFUSCATE("42_InputText4_Enter Value To Hook"),
            OBFUSCATE("43_InputText4_Enter Update Offset"),
            OBFUSCATE("44_Toggle4_Hook Enable"),
    };

    int total = (int) (sizeof features / sizeof features[0]);
    jobjectArray ret = env->NewObjectArray(total, env->FindClass(OBFUSCATE("java/lang/String")), nullptr);
    for (int i = 0; i < total; i++) {
        jstring item = env->NewStringUTF(features[i]);
        env->SetObjectArrayElement(ret, i, item);
        env->DeleteLocalRef(item);
    }

    //The original Java may call this method several times, start the check only once
    static bool checkStarted = false;
    if (!checkStarted) {
        checkStarted = true;
        pthread_t thread;
        pthread_create(&thread, nullptr, antiLeech, nullptr);
    }
    return ret;
}

JNIEXPORT void JNICALL
Java_Killshot_Tester_launcher_Preferences_Changes(JNIEnv *env, jclass clazz, jobject context,
                                                  jint featNum, jstring featName, jint value,
                                                  jboolean boolean, jstring str) {
    const std::string text = toString(env, str);
    const char *error = nullptr;
    //Radio buttons send 1 = OFF, 2 = bool, 3 = int, 4 = float
    const int type = (value >= 1 && value <= 4) ? value - 1 : TYPE_OFF;

    switch (featNum) {
        //---- Patching ----
        case PATCH_OFFSET: patchOffsetText = text; break;
        case PATCH_HEX: patchHexText = text; break;
        case PATCH_ENABLE:
            if (boolean) {
                error = enablePatch();
                showMessage(env, context, error ? error : "Offset patched");
            } else if (patchActive) {
                error = disablePatch();
                showMessage(env, context, error ? error : "Restoring offset");
            }
            break;
        case LIB_NAME: pendingLib = text; break;
        case LIB_SET:
            if (pendingLib.empty() || pendingLib.find('/') != std::string::npos) {
                showMessage(env, context, "Enter a lib name like libil2cpp.so");
            } else {
                targetLib = pendingLib;
                showMessage(env, context, ("Target lib: " + targetLib).c_str());
            }
            break;

        //---- Hooking ----
        case HOOK_TYPE: hookInput.type = type; break;
        case HOOK_OFFSET: hookInput.offset = text; break;
        case HOOK_VALUE: hookInput.value = text; break;
        case HOOK_ENABLE: {
            static bool on = false;
            if (boolean) {
                //Only one hook from this tab is active at a time
                for (ReturnHook &h : returnHooks) if (h.type != TYPE_VOIDSKIP) h.enabled.store(false);
                error = enableReturnHook();
                on = error == nullptr;
                showMessage(env, context, error ? error : "Hook enabled");
            } else if (on) {
                for (ReturnHook &h : returnHooks) if (h.type != TYPE_VOIDSKIP) h.enabled.store(false);
                on = false;
                showMessage(env, context, "Hook disabled");
            }
            break;
        }

        //---- Call Void ----
        case CALLVOID_TYPE: callVoidSelected = (value == 2); break;
        case CALLVOID_OFFSET: callVoidOffset = text; break;
        case CALLVOID_ENABLE:
            if (boolean) {
                error = enableCallVoid();
                showMessage(env, context, error ? error : "Void function disabled (Call Void on)");
            } else if (callVoidOn) {
                disableCallVoid();
                showMessage(env, context, "Void function restored");
            }
            break;

        //---- Void ----
        case VOID_TYPE: voidInput.type = type; break;
        case VOID_OFFSET: voidInput.offset = text; break;
        case VOID_VALUE: voidInput.value = text; break;
        case VOID_UPDATE: voidInput.update = text; break;
        case VOID_ENABLE:
            if (boolean) {
                error = enableVoid();
                showMessage(env, context, error ? error : "Void hook enabled");
            } else if (voidAction.slot.exchange(-1) >= 0) {
                showMessage(env, context, "Void hook disabled");
            }
            break;

        //---- Field ----
        case FIELD_TYPE: fieldInput.type = type; break;
        case FIELD_OFFSET: fieldInput.offset = text; break;
        case FIELD_VALUE: fieldInput.value = text; break;
        case FIELD_UPDATE: fieldInput.update = text; break;
        case FIELD_ENABLE:
            if (boolean) {
                error = enableField();
                showMessage(env, context, error ? error : "Field hook enabled");
            } else if (fieldAction.slot.exchange(-1) >= 0) {
                showMessage(env, context, "Field hook disabled");
            }
            break;

        default:
            break;
    }
    if (error) LOGE("Feature %d: %s", (int) featNum, error);
}
}
