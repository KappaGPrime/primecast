// Cattura dello schermo su iPhone. Gira fuori dall'app (iOS lo vuole così): prende le immagini dello schermo,
// ci disegna sopra le scritte della scena, le codifica e le passa all'app, che le manda in diretta o al PC.
#import <Foundation/Foundation.h>
#import <CoreMedia/CoreMedia.h>

#define PB_GRUPPO @"group.com.kappagprime.primebroadcaster"

@interface PbMotore : NSObject
@property (copy) void (^finito)(NSString *_Nullable motivo); // l'app ha chiuso (motivo nullo = fine voluta)
- (void)partiConPorta:(int)porta chiave:(NSString *_Nonnull)chiave;
- (void)schermo:(CMSampleBufferRef _Nonnull)b verso:(uint32_t)verso;
- (void)suono:(CMSampleBufferRef _Nonnull)b;
- (void)ferma;
@end
