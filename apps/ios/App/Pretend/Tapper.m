// Only to find out where a tap is lost. Not to be merged. It puts touches on the button from inside the app, as WebKit's own
// tests do, and counts those that UIKit sends on.
#import <UIKit/UIKit.h>
#import <dlfcn.h>
#import <mach/mach_time.h>
#import <objc/message.h>
#import <objc/runtime.h>

typedef const void *HIDEvent;
static HIDEvent (*MakeHand)(CFAllocatorRef, uint64_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, double, double, double, double,
                            double, Boolean, Boolean, uint32_t);
static HIDEvent (*MakeFinger)(CFAllocatorRef, uint64_t, uint32_t, uint32_t, uint32_t, double, double, double, double, double, Boolean,
                              Boolean, uint32_t);
static void (*Append)(HIDEvent, HIDEvent, uint32_t);
static void (*SetInteger)(HIDEvent, uint32_t, CFIndex);
static void (*SetFloat)(HIDEvent, uint32_t, double);
static void (*SetInfo)(HIDEvent, uint32_t, uint8_t, uint8_t, CFStringRef, CFTimeInterval, float);

static int asked, began, ended;
static double downAt;
static NSMutableArray<NSString *> *seen;

static void Say(NSString *said) {
  FILE *file = fopen("/tmp/taps.log", "a");
  if (file == NULL) { return; }
  fprintf(file, "%.3f tapper %s\n", NSDate.date.timeIntervalSince1970, said.UTF8String);
  fclose(file);
}

static UIWindow *Window(void) {
  for (UIScene *scene in UIApplication.sharedApplication.connectedScenes) {
    if (![scene isKindOfClass:UIWindowScene.class]) { continue; }
    for (UIWindow *window in ((UIWindowScene *)scene).windows) {
      if (window.isKeyWindow) { return window; }
    }
  }
  return nil;
}

static void Touch(BOOL down) {
  UIWindow *window = Window();
  if (window == nil) { return; }
  uint64_t now = mach_absolute_time();
  uint32_t mask = 0x2 | 0x20;  // Touch, identity.
  HIDEvent hand = MakeHand(NULL, now, 3, 0, 0, mask, 0, 0, 0, 0, 0, 0, false, down, 0);
  SetInteger(hand, 0xB0019, 1);  // On the phone's own screen.
  HIDEvent finger = MakeFinger(NULL, now, 2, 2, mask, 324, 198, 0, 0, 0, down, down, 0);
  SetFloat(finger, 0xB0014, down ? 5 : 0);
  SetFloat(finger, 0xB0015, down ? 5 : 0);
  Append(hand, finger, 0);
  uint32_t context = ((uint32_t(*)(id, SEL))objc_msgSend)(window, NSSelectorFromString(@"_contextId"));
  SetInfo(hand, context, false, false, NULL, 0, 0);
  ((void (*)(id, SEL, HIDEvent))objc_msgSend)(UIApplication.sharedApplication, NSSelectorFromString(@"_enqueueHIDEvent:"), hand);
  CFRelease(finger);
  CFRelease(hand);
}

static void After(double seconds, dispatch_block_t act) {
  dispatch_after(dispatch_time(DISPATCH_TIME_NOW, (int64_t)(seconds * NSEC_PER_SEC)), dispatch_get_main_queue(), act);
}

static void Tap(void) {
  static int lastBegan;
  lastBegan = began;
  asked += 1;
  [seen removeAllObjects];
  downAt = NSDate.date.timeIntervalSince1970;
  Touch(YES);
  After(0.04 + arc4random_uniform(40) / 1000.0, ^{
    Touch(NO);
    After(0.06 + arc4random_uniform(100) / 1000.0, ^{
      if (began == lastBegan) {
        Say([NSString stringWithFormat:@"lost %s, down at %.3f, hit tests: %@", getenv("TRY"), downAt,
                                       [seen componentsJoinedByString:@" | "]]);
      }
      if (asked % 20 == 0) { Say([NSString stringWithFormat:@"%s asked %d began %d ended %d", getenv("TRY"), asked, began, ended]); }
      Tap();
    });
  });
}

@interface UIApplication (Tapper)
@end

@implementation UIApplication (Tapper)
- (void)tapper_sendEvent:(UIEvent *)event {
  for (UITouch *touch in event.allTouches) {
    if (touch.phase == UITouchPhaseBegan) { began += 1; }
    if (touch.phase == UITouchPhaseEnded) { ended += 1; }
  }
  [self tapper_sendEvent:event];
}
@end

@interface UIWindow (Tapper)
@end

@implementation UIWindow (Tapper)
- (UIView *)tapper_hitTest:(CGPoint)point withEvent:(UIEvent *)event {
  UIView *hit = [self tapper_hitTest:point withEvent:event];
  [seen addObject:[NSString stringWithFormat:@"%@ finds %@", NSStringFromClass(self.class), NSStringFromClass(hit.class)]];
  return hit;
}
@end

static void Swap(Class type, SEL own, SEL ours) {
  Method one = class_getInstanceMethod(type, own);
  Method other = class_getInstanceMethod(type, ours);
  if (class_addMethod(type, own, method_getImplementation(other), method_getTypeEncoding(other))) {
    class_replaceMethod(type, ours, method_getImplementation(one), method_getTypeEncoding(one));
  } else {
    method_exchangeImplementations(one, other);
  }
}

static void *Find(const char *name) {
  void *found = dlsym(RTLD_DEFAULT, name);
  Say([NSString stringWithFormat:@"%s %s", name, found == NULL ? "isn't there" : "is there"]);
  return found;
}

__attribute__((constructor)) static void Start(void) {
  if (getenv("TAP") == NULL) { return; }
  seen = [NSMutableArray array];
  Swap(UIApplication.class, @selector(sendEvent:), @selector(tapper_sendEvent:));
  Swap(UIWindow.class, @selector(hitTest:withEvent:), @selector(tapper_hitTest:withEvent:));
  After(8, ^{
    MakeHand = Find("IOHIDEventCreateDigitizerEvent");
    MakeFinger = Find("IOHIDEventCreateDigitizerFingerEvent");
    Append = Find("IOHIDEventAppendEvent");
    SetInteger = Find("IOHIDEventSetIntegerValue");
    SetFloat = Find("IOHIDEventSetFloatValue");
    SetInfo = Find("BKSHIDEventSetDigitizerInfo");
    if (MakeHand && MakeFinger && Append && SetInteger && SetFloat && SetInfo) { Tap(); }
  });
}
