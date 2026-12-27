// Windows, timers and libraries on macOS. Compiled with ARC.
#import <Cocoa/Cocoa.h>
#include <dlfcn.h>
#include <pthread.h>
#include <pthread/qos.h>

#include <map>
#include <stdexcept>

#include "Plugin.h"

@interface RiffDelegate : NSObject <NSWindowDelegate>
@property(nonatomic) std::function<void()>* closed;
@property(nonatomic) std::function<void(int, int)>* sized;
@end
@implementation RiffDelegate
- (BOOL)windowShouldClose:(NSWindow*)w { if (self.closed) (*self.closed)(); return NO; }
- (void)windowDidResize:(NSNotification*)n { NSRect r = [[(NSWindow*)n.object contentView] frame]; if (self.sized) (*self.sized)((int)r.size.width, (int)r.size.height); }
@end

namespace riff::desk {
namespace {
std::map<int, NSTimer*> gTimers;
int gNext = 0, gCode = 0;

class MacWindow final : public Window {
public:
    MacWindow(int width, int height) {
        mWindow = [[NSWindow alloc] initWithContentRect:NSMakeRect(0, 0, width, height) styleMask:kFixed backing:NSBackingStoreBuffered defer:NO];
        mWindow.releasedWhenClosed = NO;
        mWindow.level = NSFloatingWindowLevel;  // over the app, whose window is another program's
        mDelegate = [RiffDelegate new];
        mClosed = [this] { if (closed) closed(); };
        mSized = [this](int w, int h) { if (!mOwn && dragged) dragged(w, h); };
        mDelegate.closed = &mClosed; mDelegate.sized = &mSized;
        mWindow.delegate = mDelegate;
        [mWindow center];
    }
    ~MacWindow() override { mWindow.delegate = nil; mDelegate.closed = nullptr; mDelegate.sized = nullptr; [mWindow orderOut:nil]; [mWindow close]; }
    void* view() override { return (__bridge void*)mWindow.contentView; }
    void resize(int w, int h) override {
        mOwn = true;
        mWindow.styleMask = dragged ? kFixed | NSWindowStyleMaskResizable : kFixed;
        const CGFloat top = NSMaxY(mWindow.frame);
        [mWindow setContentSize:NSMakeSize(w, h)];
        [mWindow setFrameTopLeftPoint:NSMakePoint(NSMinX(mWindow.frame), top)];
        mOwn = false;
    }
    void show(const std::string& title) override { mWindow.title = @(title.c_str()); [mWindow makeKeyAndOrderFront:nil]; [NSApp activateIgnoringOtherApps:YES]; }
private:
    static constexpr NSWindowStyleMask kFixed = NSWindowStyleMaskTitled | NSWindowStyleMaskClosable | NSWindowStyleMaskMiniaturizable;
    NSWindow* mWindow;
    RiffDelegate* mDelegate;
    std::function<void()> mClosed;
    std::function<void(int, int)> mSized;
    bool mOwn = false;
};
}  // namespace

void begin() { [NSApplication sharedApplication]; NSApp.activationPolicy = NSApplicationActivationPolicyAccessory; }  // no icon of its own in the Dock
void post(std::function<void()> f) { auto call = std::make_shared<std::function<void()>>(std::move(f)); dispatch_async(dispatch_get_main_queue(), ^{ (*call)(); }); }
void quit(int code) {
    post([code] {
        gCode = code;
        [NSApp stop:nil];
        // It stops after the next event, so there must be one.
        [NSApp postEvent:[NSEvent otherEventWithType:NSEventTypeApplicationDefined location:NSZeroPoint modifierFlags:0 timestamp:0 windowNumber:0 context:nil subtype:0 data1:0 data2:0] atStart:YES];
    });
}
int run() { [NSApp run]; return gCode; }
int every(int ms, std::function<void()> f) {
    auto call = std::make_shared<std::function<void()>>(std::move(f));
    NSTimer* t = [NSTimer timerWithTimeInterval:ms / 1000.0 repeats:YES block:^(NSTimer*) { (*call)(); }];
    [[NSRunLoop mainRunLoop] addTimer:t forMode:NSRunLoopCommonModes];
    gTimers[++gNext] = t;
    return gNext;
}
int watch(int, std::function<void()>) { return ++gNext; }
void drop(int id) { if (const auto t = gTimers.find(id); t != gTimers.end()) { [t->second invalidate]; gTimers.erase(t); } }
void urgent() { pthread_set_qos_class_self_np(QOS_CLASS_USER_INTERACTIVE, 0); }
std::unique_ptr<Window> window(int width, int height, bool) { return std::make_unique<MacWindow>(width, height); }

Library::Library(const std::string& path) {
    NSURL* url = [NSURL fileURLWithPath:@(path.c_str())];
    BOOL folder = NO;
    if ([NSFileManager.defaultManager fileExistsAtPath:url.path isDirectory:&folder] && !folder) {  // a library by itself, as the tests have
        handle = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!handle) throw std::runtime_error(dlerror());
        return;
    }
    CFBundleRef b = CFBundleCreate(kCFAllocatorDefault, (__bridge CFURLRef)url);
    if (!b) throw std::runtime_error("It is not a plug-in.");
    CFErrorRef why = nullptr;
    if (!CFBundleLoadExecutableAndReturnError(b, &why)) {
        NSError* e = CFBridgingRelease(why);
        throw std::runtime_error(e.code == NSExecutableArchitectureMismatchError ? "The plug-in is for the other kind of Mac." : e ? e.localizedDescription.UTF8String : "The Mac could not load the plug-in.");
    }
    bundle = b;
}
Library::~Library() = default;  // plug-ins leave threads and handlers behind, so their code stays
void* Library::find(const char* name) const {
    if (handle) return dlsym(handle, name);
    auto* b = (CFBundleRef)bundle;
    if (void* f = CFBundleGetFunctionPointerForName(b, (__bridge CFStringRef) @(name))) return f;
    return CFBundleGetDataPointerForName(b, (__bridge CFStringRef) @(name));
}

}  // namespace riff::desk
