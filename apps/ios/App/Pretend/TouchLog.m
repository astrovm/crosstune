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

@interface UIApplication (TouchLog)
@end

@implementation UIApplication (TouchLog)
+ (void)load {
  method_exchangeImplementations(
    class_getInstanceMethod(self, @selector(sendEvent:)), class_getInstanceMethod(self, @selector(touchLog_sendEvent:)));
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
