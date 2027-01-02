// Solo per le prove sul simulatore (che non sa trasmettere lo schermo): fa la parte di iOS e dà a PbMotore uno schermo e un suono finti.
// prova <porta:chiave> <secondi>: nell'ultima metà il «gioco» è in orizzontale
#import "PbMotore.h"
#import <CoreVideo/CoreVideo.h>
#import <CoreGraphics/CoreGraphics.h>
#import <CoreText/CoreText.h>
#import <Metal/Metal.h>
#include <mach/mach.h>

static CMSampleBufferRef immagine(CVPixelBufferPoolRef pool, int n, BOOL girato) {
    CVPixelBufferRef b = NULL; CVPixelBufferPoolCreatePixelBuffer(NULL, pool, &b); CVPixelBufferLockBaseAddress(b, 0); int w = 1179, h = 2556, s = (int)CVPixelBufferGetBytesPerRowOfPlane(b, 0), u = (int)CVPixelBufferGetBytesPerRowOfPlane(b, 1); uint8_t *y = CVPixelBufferGetBaseAddressOfPlane(b, 0), *c = CVPixelBufferGetBaseAddressOfPlane(b, 1);
    // disegno di prova: in alto (per chi guarda) una fascia rossa, in basso blu, un quadrato bianco che si muove, righe che scorrono
    for (int r = 0; r < h; r++) for (int k = 0; k < w; k++) { int vx = girato ? r : k, vy = girato ? w - 1 - k : r, H = girato ? w : h, W = girato ? h : w; int Y = 60 + ((vx + n * 6) / 80 % 2) * 30; if (vy < H / 8) Y = 63; else if (vy > H * 7 / 8) Y = 32; int qx = (n * 12) % (W - 200); if (vx > qx && vx < qx + 200 && abs(vy - H / 2) < 100) Y = 235; y[r * s + k] = Y; }
    for (int r = 0; r < h / 2; r++) for (int k = 0; k < (w + 1) / 2; k++) { int vy = girato ? w / 2 - 1 - k : r, H = girato ? w / 2 : h / 2; uint8_t a = 128, z = 128; if (vy < H / 8) { a = 102; z = 240; } else if (vy > H * 7 / 8) { a = 240; z = 118; } c[r * u + k * 2] = a; c[r * u + k * 2 + 1] = z; }
    CVPixelBufferUnlockBaseAddress(b, 0); CMVideoFormatDescriptionRef f; CMVideoFormatDescriptionCreateForImageBuffer(NULL, b, &f); CMSampleTimingInfo t = {CMTimeMake(1, 30), CMClockGetTime(CMClockGetHostTimeClock()), kCMTimeInvalid}; CMSampleBufferRef o; CMSampleBufferCreateForImageBuffer(NULL, b, true, NULL, NULL, f, &t, &o); CFRelease(f); CVPixelBufferRelease(b); return o;
}
static CMSampleBufferRef suono(int64_t *n) { // come quello di iOS: 44100, stereo, 16 bit «al contrario»
    AudioStreamBasicDescription d = {44100, kAudioFormatLinearPCM, kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked | kAudioFormatFlagIsBigEndian, 4, 1, 4, 2, 16, 0}; int q = 1024; int16_t *p = malloc(q * 4); for (int i = 0; i < q; i++) { int16_t v = CFSwapInt16HostToBig((int16_t)(sin((*n + i) * 2 * M_PI * 660 / 44100) * 9000)); p[i * 2] = v; p[i * 2 + 1] = v; }
    CMBlockBufferRef b; CMBlockBufferCreateWithMemoryBlock(NULL, p, q * 4, kCFAllocatorMalloc, NULL, 0, q * 4, 0, &b); CMAudioFormatDescriptionRef f; CMAudioFormatDescriptionCreate(NULL, &d, 0, NULL, 0, NULL, NULL, &f); CMSampleBufferRef o; CMAudioSampleBufferCreateReadyWithPacketDescriptions(NULL, b, f, q, CMTimeMake(*n, 44100), NULL, &o); CFRelease(b); CFRelease(f); *n += q; return o;
}
static long memoria(void) { task_vm_info_data_t v; mach_msg_type_number_t c = TASK_VM_INFO_COUNT; return task_info(mach_task_self(), TASK_VM_INFO, (task_info_t)&v, &c) ? -1 : (long)(v.phys_footprint >> 20); }
@interface PbMotore (Prova)
- (void)ordine:(uint8_t)tipo dati:(const uint8_t *)p lunghi:(size_t)n;
@end
int pb_fatte = 0;
// quanta memoria usa la parte che prende lo schermo componendo una scena 1080x1920 con due scritte grandi (iOS ne concede 50 MB).
// Va misurata sul Mac (costruita per macOS): nel simulatore la scheda grafica sta in un altro programma e la sua memoria non si vede
static void misura(CVPixelBufferPoolRef pool, BOOL codifica) { @autoreleasepool {
    if (!codifica) setenv("PB_SENZA", "1", 1); CMSampleBufferRef f[3]; for (int i = 0; i < 3; i++) f[i] = immagine(pool, i * 9, NO); long m0 = memoria(); PbMotore *m = [PbMotore new]; dispatch_queue_t q = [m valueForKey:@"fila"]; pb_fatte = 0;
    int32_t v[7] = {7, 1080, 1920, 30, 6000000, 0, 0}; float s = 2; memcpy(&v[5], &s, 4); NSData *dv = [NSData dataWithBytes:v length:28]; dispatch_sync(q, ^{ [m ordine:1 dati:dv.bytes lunghi:28]; }); long m1 = memoria();
    for (int k = 1; k <= 2; k++) @autoreleasepool { NSMutableData *d = [NSMutableData dataWithLength:28 + 540 * 960 * 4]; int32_t h[3] = {k, 540, 960}; float r[4] = {0, 0, 1, 1}; memcpy(d.mutableBytes, h, 12); memcpy((uint8_t *)d.mutableBytes + 12, r, 16); memset((uint8_t *)d.mutableBytes + 28, 60, 540 * 960 * 4); dispatch_sync(q, ^{ [m ordine:3 dati:d.bytes lunghi:d.length]; }); }
    struct { uint32_t i; int32_t x, y, w, h; float uv[8], a; } l[3] = {{0, 0, 0, 1080, 1920, {0, 1, 1, 1, 0, 0, 1, 0}, 1}, {1, 0, 0, 1080, 1920, {0, 1, 1, 1, 0, 0, 1, 0}, 1}, {2, 40, 40, 800, 900, {0, 1, 1, 1, 0, 0, 1, 0}, 1}}; NSData *dl = [NSData dataWithBytes:l length:sizeof l]; dispatch_sync(q, ^{ [m ordine:5 dati:dl.bytes lunghi:dl.length]; });
    long alta = 0; for (int i = 0; i < 300; i++) { @autoreleasepool { [m schermo:f[i % 3] verso:1]; } usleep(33000); alta = MAX(alta, memoria()); } id<MTLDevice> g = [m valueForKey:@"dev"];
#if TARGET_OS_OSX
    char co[80]; snprintf(co, 80, "footprint %d | head -45", getpid()); fflush(stdout); system(co);
#endif
    printf("memoria %s codifica: prima %ld MB, pronta %ld MB, al massimo %ld MB (di cui nostra %ld MB, scheda grafica %lu MB), %d immagini composte\n", codifica ? "con la" : "senza", m0, m1, alta, alta - m0, (unsigned long)(g.currentAllocatedSize >> 20), pb_fatte); fflush(stdout); [m ferma]; usleep(300000); for (int i = 0; i < 3; i++) CFRelease(f[i]); unsetenv("PB_SENZA");
} }
int main(int n, char **a) { @autoreleasepool {
    if (n > 1 && !strcmp(a[1], "misura")) { CVPixelBufferPoolRef z; CVPixelBufferPoolCreate(NULL, NULL, (__bridge CFDictionaryRef)@{(id)kCVPixelBufferPixelFormatTypeKey: @(kCVPixelFormatType_420YpCbCr8BiPlanarFullRange), (id)kCVPixelBufferWidthKey: @1179, (id)kCVPixelBufferHeightKey: @2556, (id)kCVPixelBufferIOSurfacePropertiesKey: @{}, (id)kCVPixelBufferMetalCompatibilityKey: @YES}, &z); misura(z, NO); misura(z, YES); return 0; }
    NSArray *p = [@(a[1]) componentsSeparatedByString:@":"]; double durata = n > 2 ? atof(a[2]) : 20; PbMotore *m = [PbMotore new]; __block BOOL via = NO; m.finito = ^(NSString *s) { NSLog(@"finita: %@", s); via = YES; }; [m partiConPorta:[p[0] intValue] chiave:p[1]];
    CVPixelBufferPoolRef pool; CVPixelBufferPoolCreate(NULL, NULL, (__bridge CFDictionaryRef)@{(id)kCVPixelBufferPixelFormatTypeKey: @(kCVPixelFormatType_420YpCbCr8BiPlanarFullRange), (id)kCVPixelBufferWidthKey: @1179, (id)kCVPixelBufferHeightKey: @2556, (id)kCVPixelBufferIOSurfacePropertiesKey: @{}, (id)kCVPixelBufferMetalCompatibilityKey: @YES}, &pool);
    dispatch_async(dispatch_get_global_queue(0, 0), ^{ int64_t k = 0; CFAbsoluteTime t0 = CFAbsoluteTimeGetCurrent(); while (!via) { @autoreleasepool { CMSampleBufferRef s = suono(&k); [m suono:s]; CFRelease(s); } double z = t0 + k / 44100.0 - CFAbsoluteTimeGetCurrent(); if (z > 0) usleep(z * 1e6); } });
    CFAbsoluteTime t0 = CFAbsoluteTimeGetCurrent(); int i = 0; long alta = 0; while (!via && CFAbsoluteTimeGetCurrent() - t0 < durata) { @autoreleasepool { BOOL g = CFAbsoluteTimeGetCurrent() - t0 > durata / 2; CMSampleBufferRef s = immagine(pool, i++, g); [m schermo:s verso:g ? 8 : 1]; CFRelease(s); } usleep(15000);
        task_vm_info_data_t v; mach_msg_type_number_t c = TASK_VM_INFO_COUNT; if (!task_info(mach_task_self(), TASK_VM_INFO, (task_info_t)&v, &c)) { long q = (long)(v.phys_footprint >> 20); alta = MAX(alta, q); if (i % 100 == 1) fprintf(stderr, "memoria %d: %ld MB\n", i, q); } }
    printf("immagini date %d, memoria massima %ld MB\n", i, alta); [m ferma]; usleep(300000);
} return 0; }
