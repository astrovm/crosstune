// Only to find out where a tap is lost. Not to be merged.
#import <UIKit/UIKit.h>
#import <objc/runtime.h>

static void TapLog(NSString *said) {
  FILE *file = fopen("/tmp/taps.log", "a");
  if (file == NULL) { return; }
  fprintf(file, "%.3f app %s\n", NSDate.date.timeIntervalSince1970, said.UTF8String);
  fclose(file);
}

static NSString *Recognizers(UITouch *touch) {
  NSMutableArray<NSString *> *all = [NSMutableArray array];
  for (UIGestureRecognizer *one in touch.gestureRecognizers) {
    [all addObject:[NSString stringWithFormat:@"%@=%ld", NSStringFromClass(one.class), (long)one.state]];
  }
  return [all componentsJoinedByString:@","];
}

static NSString *Said(UIView *view) {
  if (view == nil) { return @"nothing"; }
  return [NSString stringWithFormat:@"%@ %d %d %.2f", NSStringFromClass(view.class), view.userInteractionEnabled, view.hidden, view.alpha];
}

static void Swap(Class type, SEL own, SEL ours) {
  Method one = class_getInstanceMethod(type, own);
  Method other = class_getInstanceMethod(type, ours);
  if (class_addMethod(type, own, method_getImplementation(other), method_getTypeEncoding(other))) {
    class_replaceMethod(type, ours, method_getImplementation(one), method_getTypeEncoding(one));
  } else {
    method_exchangeImplementations(one, other);
  }
}

// What a touch on the button would reach, asked all the time. Only what's new is written.
static void Probe(NSString *when) {
  static NSString *before = nil;
  for (UIScene *scene in UIApplication.sharedApplication.connectedScenes) {
    if (![scene isKindOfClass:UIWindowScene.class]) { continue; }
    for (UIWindow *window in ((UIWindowScene *)scene).windows) {
      if (![NSStringFromClass(window.class) isEqualToString:@"UIWindow"]) { continue; }
      UIView *hit = [window hitTest:CGPointMake(324, 198) withEvent:nil];
      NSString *now = [NSString stringWithFormat:@"%@ window %@ root %@", Said(hit), Said(window), Said(window.rootViewController.view)];
      if (![now isEqualToString:before]) { TapLog([NSString stringWithFormat:@"probe %@: %@", when, now]); }
      before = now;
    }
  }
}

@interface UIWindow (TouchLog)
@end

@implementation UIWindow (TouchLog)
- (UIView *)touchLog_hitTest:(CGPoint)point withEvent:(UIEvent *)event {
  UIView *hit = [self touchLog_hitTest:point withEvent:event];
  if (event != nil) { TapLog([NSString stringWithFormat:@"hit test of %@ finds %@", NSStringFromClass(self.class), Said(hit)]); }
  return hit;
}
@end

@interface UIApplication (TouchLog)
@end

@implementation UIApplication (TouchLog)
+ (void)load {
  Swap(self, @selector(sendEvent:), @selector(touchLog_sendEvent:));
  Swap(UIWindow.class, @selector(hitTest:withEvent:), @selector(touchLog_hitTest:withEvent:));
  CFRunLoopObserverRef observer = CFRunLoopObserverCreateWithHandler(
    NULL, kCFRunLoopBeforeSources | kCFRunLoopBeforeWaiting, true, 0, ^(CFRunLoopObserverRef one, CFRunLoopActivity activity) {
      if (UIApplication.sharedApplication != nil) { Probe(activity == kCFRunLoopBeforeSources ? @"before sources" : @"before waiting"); }
    });
  CFRunLoopAddObserver(CFRunLoopGetMain(), observer, kCFRunLoopCommonModes);
  // How long the main thread stands still.
  dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INTERACTIVE, 0), ^{
    while (true) {
      NSDate *asked = NSDate.date;
      dispatch_semaphore_t done = dispatch_semaphore_create(0);
      dispatch_async(dispatch_get_main_queue(), ^{ dispatch_semaphore_signal(done); });
      dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER);
      NSTimeInterval took = -asked.timeIntervalSinceNow;
      if (took > 0.1) { TapLog([NSString stringWithFormat:@"main stood still %.3f", took]); }
      [NSThread sleepForTimeInterval:0.02];
    }
  });
}

- (void)touchLog_sendEvent:(UIEvent *)event {
  NSTimeInterval late = NSProcessInfo.processInfo.systemUptime - event.timestamp;
  TapLog([NSString stringWithFormat:@"event %ld with %lu touches", (long)event.type, (unsigned long)event.allTouches.count]);
  for (UITouch *touch in event.allTouches) {
    CGPoint at = [touch locationInView:nil];
    TapLog([NSString stringWithFormat:@"touch %ld at %.0f,%.0f late %.3f view %@", (long)touch.phase, at.x, at.y, late,
                                      NSStringFromClass(touch.view.class)]);
  }
  [self touchLog_sendEvent:event];
  for (UITouch *touch in event.allTouches) {
    TapLog([NSString stringWithFormat:@"after %ld view %@ %p recognizers %@", (long)touch.phase, NSStringFromClass(touch.view.class),
                                      (__bridge void *)touch.view, Recognizers(touch)]);
  }
}
@end
