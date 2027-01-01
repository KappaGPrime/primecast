// La parte che iOS accende quando premi «Avvia trasmissione»
#import <ReplayKit/ReplayKit.h>
#import "PbMotore.h"

@interface PbSchermo : RPBroadcastSampleHandler
@end
@implementation PbSchermo { PbMotore *_m; BOOL _finita; }
static NSString *frase(NSString *it, NSString *en) { return [NSLocale.preferredLanguages.firstObject hasPrefix:@"it"] ? it : en; }
- (void)fine:(NSString *)m {
    if (_finita) return; _finita = YES;
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wnonnull"
    if (!m) { [self finishBroadcastWithError:nil]; return; } // chiusa dall'app: nessun avviso
#pragma clang diagnostic pop
    NSString *t = [m isEqualToString:@"niente"] ? frase(@"Apri Prime Broadcaster e avvia da lì l'invio dello schermo.", @"Open Prime Broadcaster and start sending the screen from there.") : frase(@"Prime Broadcaster si è chiusa: riaprila e riparti.", @"Prime Broadcaster was closed: open it and start again.");
    [self finishBroadcastWithError:[NSError errorWithDomain:@"PrimeBroadcaster" code:1 userInfo:@{NSLocalizedDescriptionKey: t, NSLocalizedFailureReasonErrorKey: t}]];
}
- (void)broadcastStartedWithSetupInfo:(NSDictionary *)i {
    NSURL *u = [[NSFileManager.defaultManager containerURLForSecurityApplicationGroupIdentifier:PB_GRUPPO] URLByAppendingPathComponent:@"schermo.txt"]; NSArray *p = u ? [[NSString stringWithContentsOfURL:u encoding:NSUTF8StringEncoding error:NULL] componentsSeparatedByString:@":"] : nil;
    if (p.count != 2) { [self fine:@"niente"]; return; } _m = [PbMotore new]; __weak PbSchermo *io = self; _m.finito = ^(NSString *m) { dispatch_async(dispatch_get_main_queue(), ^{ [io fine:m]; }); }; [_m partiConPorta:[p[0] intValue] chiave:p[1]];
}
- (void)broadcastFinished { _finita = YES; _m.finito = nil; [_m ferma]; }
- (void)processSampleBuffer:(CMSampleBufferRef)b withType:(RPSampleBufferType)t {
    if (t == RPSampleBufferTypeVideo) { NSNumber *v = (__bridge NSNumber *)CMGetAttachment(b, (__bridge CFStringRef)RPVideoSampleOrientationKey, NULL); [_m schermo:b verso:v ? v.unsignedIntValue : 1]; }
    else if (t == RPSampleBufferTypeAudioApp) [_m suono:b];
}
@end
