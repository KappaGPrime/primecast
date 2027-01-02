#import "PbMotore.h"
#import <AVFAudio/AVFAudio.h>
#import <CommonCrypto/CommonDigest.h>
#import <CoreVideo/CoreVideo.h>
#import <Metal/Metal.h>
#import <VideoToolbox/VideoToolbox.h>
#import <arpa/inet.h>
#import <netinet/tcp.h>
#import <sys/socket.h>
#import <time.h>
#import <TargetConditionals.h>
#if !TARGET_OS_OSX
#import <os/proc.h>
#endif

// dall'app
enum { A_VIDEO = 1, A_VIDEO_VIA, A_IMMAGINE, A_IMMAGINE_VIA, A_LISTA, A_BITRATE, A_CHIAVE, A_ANTEPRIMA, A_FINE };
// verso l'app
enum { E_MISURA = 1, E_TESTA, E_VIDEO, E_SUONO, E_ANTEPRIMA, E_DIARIO, E_PAUSA };
#define MAX_CODA (6 * 1024 * 1024)

typedef struct { uint32_t imm; int32_t x, y, w, h; float uv[8]; float alfa; } Riq;          // un riquadro della scena
typedef struct { float p[4][4]; } Vert;
typedef struct { float kx, ky, sx, sy, alfa; int32_t verso, pieno, giu; } Par;                // parametri dello shader

static int64_t adesso(void) { return (int64_t)clock_gettime_nsec_np(CLOCK_UPTIME_RAW); }

static NSString *const CODICE = @"#include <metal_stdlib>\nusing namespace metal;\n"
"struct V { float4 p [[position]]; float2 uv; };\n"
"struct P { float kx, ky, sx, sy, alfa; int verso, pieno, giu; };\n"
"vertex V v(uint i [[vertex_id]], constant float4 *q [[buffer(0)]]) { V o; o.p = float4(q[i].xy, 0, 1); o.uv = q[i].zw; return o; }\n"
"constexpr sampler s(filter::linear, address::clamp_to_edge);\n"
// colore -> luminosità e tinta come le vuole il video (BT.709, misura ridotta)
"static float2 tinta(float3 c, float a) { return float2(dot(c, float3(-0.10064, -0.33857, 0.43922)), dot(c, float3(0.43922, -0.39894, -0.04027))) + a * 128.0 / 255.0; }\n"
"static float luce(float3 c, float a) { return dot(c, float3(0.18259, 0.61423, 0.06201)) + a * 16.0 / 255.0; }\n"
// immagini della scena (già moltiplicate per la trasparenza); «sx,sy» + «kx,ky» = parte ritagliata
"static float4 imm(V i, texture2d<float> t, constant P &a) { return t.sample(s, (i.uv - float2(a.sx, a.sy)) * float2(a.kx, a.ky)) * a.alfa; }\n"
"fragment float4 iY(V i [[stage_in]], texture2d<float> t [[texture(0)]], constant P &a [[buffer(0)]]) { float4 c = imm(i, t, a); return float4(luce(c.rgb, c.a), 0, 0, c.a); }\n"
"fragment float4 iC(V i [[stage_in]], texture2d<float> t [[texture(0)]], constant P &a [[buffer(0)]]) { float4 c = imm(i, t, a); return float4(tinta(c.rgb, c.a), 0, c.a); }\n"
// schermo: dentro il riquadro con le sue proporzioni, raddrizzato; fuori è nero
"static bool dove(float2 uv, constant P &a, thread float2 &q) { float2 p = (uv - 0.5) * float2(a.kx, a.ky) + 0.5; if (any(p < 0.0) || any(p > 1.0)) return false;\n"
"  q = a.verso == 6 ? float2(p.y, 1.0 - p.x) : a.verso == 8 ? float2(1.0 - p.y, p.x) : a.verso == 3 ? 1.0 - p : p; return true; }\n"
"fragment float4 sY(V i [[stage_in]], texture2d<float> t [[texture(0)]], constant P &a [[buffer(0)]]) { float2 q; float y = 16.0 / 255.0; if (dove(i.uv, a, q)) { y = t.sample(s, q).r; if (a.pieno) y = y * 219.0 / 255.0 + 16.0 / 255.0; } return float4(y * a.alfa, 0, 0, a.alfa); }\n"
"fragment float4 sC(V i [[stage_in]], texture2d<float> t [[texture(0)]], constant P &a [[buffer(0)]]) { float2 q; float2 c = 128.0 / 255.0; if (dove(i.uv, a, q)) { c = t.sample(s, q).rg; if (a.pieno) c = (c - 128.0 / 255.0) * 224.0 / 255.0 + 128.0 / 255.0; } return float4(c * a.alfa, 0, a.alfa); }\n"
// copia a colori per l'anteprima nell'app
"fragment float4 sA(V i [[stage_in]], texture2d<float> t [[texture(0)]], texture2d<float> u [[texture(1)]], constant P &a [[buffer(0)]]) { float2 q; if (!dove(i.uv, a, q)) return float4(0, 0, 0, 1); float y = t.sample(s, q).r; float2 c = u.sample(s, q).rg - 128.0 / 255.0;\n"
"  if (a.pieno) c *= 1.0; else { y = (y - 16.0 / 255.0) * 255.0 / 219.0; c *= 255.0 / 224.0; } return float4(saturate(float3(y + 1.5748 * c.y, y - 0.18732 * c.x - 0.46812 * c.y, y + 1.8556 * c.x)), 1); }\n";

@interface PbImm : NSObject
@property (strong) id<MTLTexture> t; @property float cx, cy, cw, ch;
@end
@implementation PbImm @end

@implementation PbMotore {
    int _fd; BOOL _via; dispatch_queue_t _fila, _invio; dispatch_source_t _orologio; _Atomic long _inCoda; BOOL _salta;
    // schermo
    CVPixelBufferRef _ult; uint32_t _verso; int _lw, _lh; NSLock *_l;
    // video
    VTCompressionSessionRef _vt; int _w, _h, _fps; uint32_t _id; BOOL _chiave; float _secChiave; BOOL _costante; int _bit; NSData *_testa; int _errori; int64_t _ultVideo;
    NSData *_lista; NSMutableDictionary<NSNumber *, PbImm *> *_imm;
    // disegno
    id<MTLDevice> _dev; id<MTLCommandQueue> _coda; id<MTLRenderPipelineState> _iY, _iC, _sY, _sC, _sA; CVMetalTextureCacheRef _cache; int _gpuKo; dispatch_semaphore_t _liberi;
    VTPixelTransferSessionRef _tra; VTPixelRotationSessionRef _rot; CVPixelBufferRef _girata;
    // anteprima
    int64_t _ultMem; long _minMem; int _giriMem; BOOL _stretta;
    int _aw, _ah; int64_t _ultAnt; id<MTLTexture> _ant; BOOL _antInCorso;
    // suono
    AVAudioConverter *_conv; AVAudioFormat *_formato;
}

- (instancetype)init {
    if (!(self = [super init])) return nil;
    _fd = -1; _l = [NSLock new]; _imm = [NSMutableDictionary new]; _verso = 1; _liberi = dispatch_semaphore_create(2);
    _fila = dispatch_queue_create("pb.disegno", dispatch_queue_attr_make_with_qos_class(DISPATCH_QUEUE_SERIAL, QOS_CLASS_USER_INTERACTIVE, 0));
    _invio = dispatch_queue_create("pb.invio", dispatch_queue_attr_make_with_qos_class(DISPATCH_QUEUE_SERIAL, QOS_CLASS_USER_INITIATED, 0));
    return self;
}

// ---------------------------------------------------------------- collegamento con l'app

static BOOL leggi(int fd, void *p, size_t n) { uint8_t *b = p; while (n) { ssize_t r = recv(fd, b, n, 0); if (r <= 0) { if (r < 0 && errno == EINTR) continue; return NO; } b += r; n -= r; } return YES; }
static BOOL scrivi(int fd, const void *p, size_t n) { const uint8_t *b = p; while (n) { ssize_t r = send(fd, b, n, 0); if (r <= 0) { if (r < 0 && errno == EINTR) continue; return NO; } b += r; n -= r; } return YES; }
static NSData *prova(NSString *chiave, const char *chi, const uint8_t *caso) { NSMutableData *d = [[chiave dataUsingEncoding:NSUTF8StringEncoding] mutableCopy]; [d appendBytes:chi length:3]; [d appendBytes:caso length:16]; NSMutableData *o = [NSMutableData dataWithLength:32]; CC_SHA256(d.bytes, (CC_LONG)d.length, o.mutableBytes); return o; }

- (void)partiConPorta:(int)porta chiave:(NSString *)chiave {
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        int f = socket(AF_INET, SOCK_STREAM, 0), uno = 1, grande = 1 << 20; struct timeval t = {4, 0};
        setsockopt(f, SOL_SOCKET, SO_NOSIGPIPE, &uno, 4); setsockopt(f, IPPROTO_TCP, TCP_NODELAY, &uno, 4); setsockopt(f, SOL_SOCKET, SO_SNDBUF, &grande, 4); setsockopt(f, SOL_SOCKET, SO_RCVTIMEO, &t, sizeof t); setsockopt(f, SOL_SOCKET, SO_SNDTIMEO, &t, sizeof t);
        struct sockaddr_in a = {0}; a.sin_len = sizeof a; a.sin_family = AF_INET; a.sin_port = htons(porta); a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        uint8_t io[16], suo[48]; arc4random_buf(io, 16);
        // ci si riconosce a vicenda: nessun'altra app può ricevere lo schermo
        BOOL ok = connect(f, (struct sockaddr *)&a, sizeof a) == 0 && scrivi(f, io, 16) && leggi(f, suo, 48) && memcmp(suo, prova(chiave, "app", io).bytes, 32) == 0 && scrivi(f, prova(chiave, "est", suo + 32).bytes, 32);
        if (!ok) { close(f); [self chiudi:@"niente"]; return; }
        struct timeval z = {0, 0}; setsockopt(f, SOL_SOCKET, SO_RCVTIMEO, &z, sizeof z);
        self->_fd = f; [self->_l lock]; int w = self->_lw, h = self->_lh; uint32_t v = self->_verso; [self->_l unlock]; if (w) [self misura:w alta:h verso:v];
        [self ascolta];
    });
}
- (void)chiudi:(NSString *)motivo { @synchronized (self) { if (_via) return; _via = YES; } int f = _fd; _fd = -1; if (f >= 0) { shutdown(f, SHUT_RDWR); dispatch_async(_invio, ^{ close(f); }); } dispatch_async(_fila, ^{ [self ferma_]; }); if (self.finito) self.finito(motivo); }
- (void)ferma { [self chiudi:nil]; }
- (void)ferma_ { if (_orologio) { dispatch_source_cancel(_orologio); _orologio = nil; } [self buttaVideo]; [_imm removeAllObjects]; [_l lock]; if (_ult) CVPixelBufferRelease(_ult); _ult = NULL; [_l unlock]; if (_girata) CVPixelBufferRelease(_girata); _girata = NULL; }

- (void)manda:(uint8_t)tipo testa:(const void *)t lunga:(size_t)n dati:(NSData *)d {
    int f = _fd; if (f < 0) return; NSMutableData *h = [NSMutableData dataWithCapacity:5 + n]; uint32_t tot = (uint32_t)(1 + n + d.length); [h appendBytes:&tot length:4]; [h appendBytes:&tipo length:1]; if (n) [h appendBytes:t length:n];
    _inCoda += tot; dispatch_async(_invio, ^{ if (!self->_via && !(scrivi(f, h.bytes, h.length) && (!d.length || scrivi(f, d.bytes, d.length)))) [self chiudi:@"app"]; self->_inCoda -= tot; });
}
- (void)diario:(NSString *)s { NSLog(@"PB schermo: %@", s); [self manda:E_DIARIO testa:NULL lunga:0 dati:[s dataUsingEncoding:NSUTF8StringEncoding]]; }
- (void)misura:(int)w alta:(int)h verso:(uint32_t)v { int32_t m[3] = {w, h, (int32_t)v}; [self manda:E_MISURA testa:m lunga:12 dati:nil]; }

- (void)ascolta {
    int f = _fd; while (!_via) { @autoreleasepool {
        uint32_t n; if (!leggi(f, &n, 4) || n < 1 || n > 32 * 1024 * 1024) break; NSMutableData *d = [NSMutableData dataWithLength:n]; if (!leggi(f, d.mutableBytes, n)) break;
        uint8_t tipo = *(uint8_t *)d.bytes; if (tipo == A_FINE) { [self chiudi:nil]; return; }
        // le immagini si caricano qui, una alla volta: così non si accumulano in memoria
        dispatch_sync(_fila, ^{ @autoreleasepool { [self ordine:tipo dati:(const uint8_t *)d.bytes + 1 lunghi:n - 1]; } });
    } }
    [self chiudi:@"app"];
}
- (void)ordine:(uint8_t)tipo dati:(const uint8_t *)p lunghi:(size_t)n {
    if (_via) return; int32_t v[8]; float q[4];
    switch (tipo) {
        case A_VIDEO: if (n < 28) return; memcpy(v, p, 28); _id = v[0]; _w = v[1]; _h = v[2]; _fps = MAX(1, v[3]); _costante = v[6]; memcpy(&_secChiave, &v[5], 4); [self creaVideo:v[4]]; [self orologio]; break;
        case A_VIDEO_VIA: [self buttaVideo]; _id = 0; [_imm removeAllObjects]; _lista = nil; [self orologio]; break;
        case A_IMMAGINE: { if (n < 28) return; memcpy(v, p, 12); memcpy(q, p + 12, 16); int w = v[1], h = v[2]; if (w < 1 || h < 1 || n < 28 + (size_t)w * h * 4 || ![self gpu]) return;
            PbImm *i = _imm[@(v[0])]; if (!i || i.t.width != w || i.t.height != h) { i = [PbImm new]; i.t = [_dev newTextureWithDescriptor:[MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatBGRA8Unorm width:w height:h mipmapped:NO]]; if (!i.t) return; }
            [i.t replaceRegion:MTLRegionMake2D(0, 0, w, h) mipmapLevel:0 withBytes:p + 28 bytesPerRow:w * 4]; i.cx = q[0]; i.cy = q[1]; i.cw = q[2]; i.ch = q[3]; _imm[@(v[0])] = i; break; }
        case A_IMMAGINE_VIA: if (n >= 4) { memcpy(v, p, 4); [_imm removeObjectForKey:@(v[0])]; } break;
        case A_LISTA: if (n % sizeof(Riq) == 0) _lista = [NSData dataWithBytes:p length:n]; break;
        case A_BITRATE: if (n >= 4 && _vt) { memcpy(v, p, 4); [self ritmo:v[0]]; } break;
        case A_CHIAVE: _chiave = YES; break;
        case A_ANTEPRIMA: if (n >= 8) { memcpy(v, p, 8); _aw = v[0]; _ah = v[1]; _ant = nil; [self orologio]; } break;
    }
}

// ---------------------------------------------------------------- schermo e suono, da iOS

- (void)schermo:(CMSampleBufferRef)b verso:(uint32_t)verso {
    CVPixelBufferRef p = CMSampleBufferGetImageBuffer(b); if (!p || _via) return; int w = (int)CVPixelBufferGetWidth(p), h = (int)CVPixelBufferGetHeight(p); BOOL girato = verso == 6 || verso == 8; if (girato) { int x = w; w = h; h = x; }
    CVPixelBufferRetain(p); [_l lock]; CVPixelBufferRef v = _ult; _ult = p; BOOL nuova = w != _lw || h != _lh || verso != _verso; _verso = verso; _lw = w; _lh = h; [_l unlock]; if (v) CVPixelBufferRelease(v);
    if (nuova) [self misura:w alta:h verso:verso];
}
- (void)suono:(CMSampleBufferRef)b { @autoreleasepool {
    if (_fd < 0 || _via || _inCoda > MAX_CODA) return; const AudioStreamBasicDescription *d = CMAudioFormatDescriptionGetStreamBasicDescription(CMSampleBufferGetFormatDescription(b)); CMItemCount n = CMSampleBufferGetNumSamples(b); if (!d || n <= 0) return;
    if (!_conv || memcmp(_conv.inputFormat.streamDescription, d, sizeof *d)) { AVAudioFormat *e = [[AVAudioFormat alloc] initWithStreamDescription:d]; _formato = [[AVAudioFormat alloc] initWithCommonFormat:AVAudioPCMFormatInt16 sampleRate:48000 channels:2 interleaved:YES]; _conv = e ? [[AVAudioConverter alloc] initFromFormat:e toFormat:_formato] : nil; if (!_conv) return; if (d->mChannelsPerFrame == 1) _conv.channelMap = @[@0, @0]; }
    AVAudioPCMBuffer *i = [[AVAudioPCMBuffer alloc] initWithPCMFormat:_conv.inputFormat frameCapacity:(AVAudioFrameCount)n]; if (!i) return; i.frameLength = (AVAudioFrameCount)n; if (CMSampleBufferCopyPCMDataIntoAudioBufferList(b, 0, (int32_t)n, i.mutableAudioBufferList)) return;
    AVAudioPCMBuffer *o = [[AVAudioPCMBuffer alloc] initWithPCMFormat:_formato frameCapacity:(AVAudioFrameCount)(n * 48000 / d->mSampleRate) + 64]; __block BOOL dato = NO; NSError *e = nil;
    [_conv convertToBuffer:o error:&e withInputFromBlock:^AVAudioBuffer *(AVAudioPacketCount q, AVAudioConverterInputStatus *s) { if (dato) { *s = AVAudioConverterInputStatus_NoDataNow; return nil; } dato = YES; *s = AVAudioConverterInputStatus_HaveData; return i; }];
    if (e || !o.frameLength) return; [self manda:E_SUONO testa:NULL lunga:0 dati:[NSData dataWithBytes:o.int16ChannelData[0] length:o.frameLength * 4]];
} }

// ---------------------------------------------------------------- orologio: un'immagine ogni 1/fps, anche se lo schermo è fermo

- (void)orologio {
    if (_orologio) { dispatch_source_cancel(_orologio); _orologio = nil; } if (_via || (!_vt && !_aw)) return;
    dispatch_source_t t = dispatch_source_create(DISPATCH_SOURCE_TYPE_TIMER, 0, 0, _fila); uint64_t p = NSEC_PER_SEC / (_vt ? _fps : 12); dispatch_source_set_timer(t, dispatch_time(DISPATCH_TIME_NOW, 0), p, p / 20);
    __weak PbMotore *io = self; dispatch_source_set_event_handler(t, ^{ @autoreleasepool { [io giro]; } }); _orologio = t; dispatch_resume(t);
}
- (void)giro {
    [_l lock]; CVPixelBufferRef s = _ult; if (s) CVPixelBufferRetain(s); uint32_t verso = _verso; [_l unlock]; if (!s) return;
    if (_vt && _lista) { if (_inCoda > MAX_CODA) { if (!_salta) { _salta = YES; [self diario:@"app lenta: salto immagini"]; } } else { if (_salta) { _salta = NO; _chiave = YES; } [self componi:s verso:verso]; } }
    if (_cache) CVMetalTextureCacheFlush(_cache, 0); // se no tiene in memoria le immagini già usate
    [self memoria];
    if (_aw && !_antInCorso && adesso() - _ultAnt > 80000000 && _inCoda < 2 * 1024 * 1024) { _ultAnt = adesso(); [self anteprima:s verso:verso]; }
    CVPixelBufferRelease(s);
}

// iOS chiude questa parte se passa i 50 MB: si scrive nel diario quanta ne resta e, se sta per finire, si rinuncia all'anteprima e alle scritte più pesanti
- (void)memoria {
#if !TARGET_OS_OSX
    int64_t ora = adesso(); if (ora - _ultMem < 2000000000) return; _ultMem = ora; size_t n = os_proc_available_memory(); if (!n) return; long mb = (long)(n >> 20); if (!_minMem || mb < _minMem) _minMem = mb;
    if (++_giriMem == 5 || _giriMem % 60 == 0) [self diario:[NSString stringWithFormat:@"memoria ancora libera: %ld MB (minimo %ld)", mb, _minMem]];
    if (mb < 6 && !_stretta) { _stretta = YES; _aw = 0; _ant = nil; PbImm *g = nil; NSNumber *k = nil; for (NSNumber *q in _imm) { PbImm *i = _imm[q]; if (!g || i.t.width * i.t.height > g.t.width * g.t.height) { g = i; k = q; } } if (k) [_imm removeObjectForKey:k]; [self diario:[NSString stringWithFormat:@"memoria quasi finita (%ld MB): tolgo anteprima e scritta più grande", mb]]; }
    else if (mb > 14) _stretta = NO;
#endif
}

// ---------------------------------------------------------------- disegno

- (BOOL)gpu {
    if (_sA) return YES; if (_gpuKo > 20) return NO; _dev = MTLCreateSystemDefaultDevice(); NSError *e = nil; id<MTLLibrary> l = [_dev newLibraryWithSource:CODICE options:nil error:&e];
    if (!l) { _gpuKo = 99; [self diario:[NSString stringWithFormat:@"disegno: %@", e.localizedDescription]]; return NO; }
    _coda = [_dev newCommandQueue]; CVMetalTextureCacheCreate(NULL, NULL, _dev, NULL, &_cache);
    id<MTLRenderPipelineState> (^tubo)(NSString *, MTLPixelFormat) = ^(NSString *f, MTLPixelFormat x) { MTLRenderPipelineDescriptor *d = [MTLRenderPipelineDescriptor new]; d.vertexFunction = [l newFunctionWithName:@"v"]; d.fragmentFunction = [l newFunctionWithName:f]; MTLRenderPipelineColorAttachmentDescriptor *c = d.colorAttachments[0]; c.pixelFormat = x; c.blendingEnabled = YES; c.sourceRGBBlendFactor = c.sourceAlphaBlendFactor = MTLBlendFactorOne; c.destinationRGBBlendFactor = c.destinationAlphaBlendFactor = MTLBlendFactorOneMinusSourceAlpha; return [self->_dev newRenderPipelineStateWithDescriptor:d error:NULL]; };
    _iY = tubo(@"iY", MTLPixelFormatR8Unorm); _iC = tubo(@"iC", MTLPixelFormatRG8Unorm); _sY = tubo(@"sY", MTLPixelFormatR8Unorm); _sC = tubo(@"sC", MTLPixelFormatRG8Unorm); _sA = tubo(@"sA", MTLPixelFormatBGRA8Unorm); if (!_sA) { _gpuKo = 99; [self diario:@"disegno non pronto"]; } return _sA != nil;
}
- (id<MTLTexture>)piano:(CVPixelBufferRef)b numero:(int)i tieni:(NSMutableArray *)a { CVMetalTextureRef t = NULL; if (CVMetalTextureCacheCreateTextureFromImage(NULL, _cache, b, NULL, i ? MTLPixelFormatRG8Unorm : MTLPixelFormatR8Unorm, CVPixelBufferGetWidthOfPlane(b, i), CVPixelBufferGetHeightOfPlane(b, i), i, &t) || !t) return nil; id<MTLTexture> x = CVMetalTextureGetTexture(t); [a addObject:(__bridge_transfer id)t]; return x; }
static Par parSchermo(CVPixelBufferRef s, uint32_t verso, float cw, float ch) { float w = CVPixelBufferGetWidth(s), h = CVPixelBufferGetHeight(s); if (verso == 6 || verso == 8) { float x = w; w = h; h = x; } float k = MIN(cw / w, ch / h); return (Par){cw / (w * k), ch / (h * k), 0, 0, 1, (int)verso, CVPixelBufferGetPixelFormatType(s) == kCVPixelFormatType_420YpCbCr8BiPlanarFullRange, 0}; }
static MTLRenderPassDescriptor *passo(id<MTLTexture> t, MTLClearColor c) { MTLRenderPassDescriptor *d = [MTLRenderPassDescriptor renderPassDescriptor]; d.colorAttachments[0].texture = t; d.colorAttachments[0].loadAction = MTLLoadActionClear; d.colorAttachments[0].storeAction = MTLStoreActionStore; d.colorAttachments[0].clearColor = c; return d; }

- (void)componi:(CVPixelBufferRef)s verso:(uint32_t)verso {
    CVPixelBufferPoolRef pool = VTCompressionSessionGetPixelBufferPool(_vt); CVPixelBufferRef b = NULL; if (!pool) { if (++_errori > 30) { _errori = 0; [self diario:@"codificatore fermo: lo rifaccio"]; [self creaVideo:0]; } return; }
    if (CVPixelBufferPoolCreatePixelBuffer(NULL, pool, &b) || !b) return; int64_t ns = adesso(); uint32_t id_ = _id;
    if (![self gpu] || CVPixelBufferGetPlaneCount(s) < 2) { if ([self senzaGpu:s verso:verso in:b]) [self codifica:b tempo:ns id:id_]; CVPixelBufferRelease(b); return; }
    if (dispatch_semaphore_wait(_liberi, DISPATCH_TIME_NOW)) { CVPixelBufferRelease(b); return; }
    NSMutableArray *tieni = [NSMutableArray new]; id<MTLTexture> y = [self piano:b numero:0 tieni:tieni], c = [self piano:b numero:1 tieni:tieni], ty = [self piano:s numero:0 tieni:tieni], tc = [self piano:s numero:1 tieni:tieni];
    if (!y || !c || !ty || !tc) { dispatch_semaphore_signal(_liberi); CVPixelBufferRelease(b); _gpuKo++; return; }
    id<MTLCommandBuffer> m = [_coda commandBuffer]; const Riq *l = _lista.bytes; NSUInteger n = _lista.length / sizeof(Riq); float W = _w, H = _h;
    for (int piano = 0; piano < 2; piano++) {
        id<MTLRenderCommandEncoder> e = [m renderCommandEncoderWithDescriptor:passo(piano ? c : y, piano ? MTLClearColorMake(128 / 255.0, 128 / 255.0, 0, 1) : MTLClearColorMake(16 / 255.0, 0, 0, 1))];
        for (NSUInteger i = 0; i < n; i++) { Riq r; memcpy(&r, l + i, sizeof r); PbImm *im = r.imm ? _imm[@(r.imm)] : nil; if (r.imm && !im) continue;
            float x0 = r.x / W * 2 - 1, x1 = (r.x + r.w) / W * 2 - 1, y0 = r.y / H * 2 - 1, y1 = (r.y + r.h) / H * 2 - 1; Vert v = {{{x0, y0, r.uv[0], r.uv[1]}, {x1, y0, r.uv[2], r.uv[3]}, {x0, y1, r.uv[4], r.uv[5]}, {x1, y1, r.uv[6], r.uv[7]}}};
            Par p = im ? (Par){1 / im.cw, 1 / im.ch, im.cx, im.cy, r.alfa, 0, 0, 0} : parSchermo(s, verso, W, H); p.alfa = r.alfa;
            [e setRenderPipelineState:im ? (piano ? _iC : _iY) : (piano ? _sC : _sY)]; [e setVertexBytes:&v length:sizeof v atIndex:0]; [e setFragmentBytes:&p length:sizeof p atIndex:0]; [e setFragmentTexture:im ? im.t : (piano ? tc : ty) atIndex:0]; if (im) [tieni addObject:im]; [e drawPrimitives:MTLPrimitiveTypeTriangleStrip vertexStart:0 vertexCount:4]; }
        [e endEncoding]; }
    CVPixelBufferRetain(s); [m addCompletedHandler:^(id<MTLCommandBuffer> q) { [tieni removeAllObjects]; CVPixelBufferRelease(s); BOOL ok = q.status == MTLCommandBufferStatusCompleted; NSString *err = q.error.localizedDescription; dispatch_semaphore_signal(self->_liberi);
        dispatch_async(self->_fila, ^{ if (ok) { self->_gpuKo = 0; [self codifica:b tempo:ns id:id_]; } else if (++self->_gpuKo == 8) { self->_gpuKo = 99; self->_sA = nil; [self diario:[NSString stringWithFormat:@"scheda grafica: %@. Mando lo schermo senza scritte", err]]; } CVPixelBufferRelease(b); }); }];
    [m commit];
}
// riserva: se iOS non lascia usare la scheda grafica va in onda lo schermo da solo
- (BOOL)senzaGpu:(CVPixelBufferRef)s verso:(uint32_t)verso in:(CVPixelBufferRef)b {
    if (@available(iOS 16.0, *)) {
        if (!_tra) { VTPixelTransferSessionCreate(NULL, &_tra); if (_tra) VTSessionSetProperty(_tra, kVTPixelTransferPropertyKey_ScalingMode, kVTScalingMode_Letterbox); } if (!_tra) return NO; CVPixelBufferRef o = s;
        if (verso == 3 || verso == 6 || verso == 8) { if (!_rot) VTPixelRotationSessionCreate(NULL, &_rot); if (!_rot) return NO; VTSessionSetProperty(_rot, kVTPixelRotationPropertyKey_Rotation, verso == 6 ? kVTRotation_CW90 : verso == 8 ? kVTRotation_CCW90 : kVTRotation_180);
            size_t w = CVPixelBufferGetWidth(s), h = CVPixelBufferGetHeight(s); if (verso != 3) { size_t x = w; w = h; h = x; }
            if (!_girata || CVPixelBufferGetWidth(_girata) != w || CVPixelBufferGetHeight(_girata) != h) { if (_girata) CVPixelBufferRelease(_girata); _girata = NULL; CVPixelBufferCreate(NULL, w, h, CVPixelBufferGetPixelFormatType(s), (__bridge CFDictionaryRef)@{(id)kCVPixelBufferIOSurfacePropertiesKey: @{}}, &_girata); }
            if (!_girata || VTPixelRotationSessionRotateImage(_rot, s, _girata)) return NO; o = _girata; }
        return VTPixelTransferSessionTransferImage(_tra, o, b) == 0;
    } return NO;
}
- (void)anteprima:(CVPixelBufferRef)s verso:(uint32_t)verso {
    if (![self gpu] || CVPixelBufferGetPlaneCount(s) < 2) return; NSMutableArray *tieni = [NSMutableArray new]; id<MTLTexture> ty = [self piano:s numero:0 tieni:tieni], tc = [self piano:s numero:1 tieni:tieni]; if (!ty || !tc) return;
    if (!_ant) { MTLTextureDescriptor *d = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatBGRA8Unorm width:_aw height:_ah mipmapped:NO]; d.usage = MTLTextureUsageRenderTarget; d.storageMode = MTLStorageModeShared; _ant = [_dev newTextureWithDescriptor:d]; } id<MTLTexture> t = _ant; if (!t) return; int w = _aw, h = _ah;
    id<MTLCommandBuffer> m = [_coda commandBuffer]; id<MTLRenderCommandEncoder> e = [m renderCommandEncoderWithDescriptor:passo(t, MTLClearColorMake(0, 0, 0, 1))]; Vert v = {{{-1, -1, 0, 1}, {1, -1, 1, 1}, {-1, 1, 0, 0}, {1, 1, 1, 0}}}; Par p = parSchermo(s, verso, w, h);
    [e setRenderPipelineState:_sA]; [e setVertexBytes:&v length:sizeof v atIndex:0]; [e setFragmentBytes:&p length:sizeof p atIndex:0]; [e setFragmentTexture:ty atIndex:0]; [e setFragmentTexture:tc atIndex:1]; [e drawPrimitives:MTLPrimitiveTypeTriangleStrip vertexStart:0 vertexCount:4]; [e endEncoding];
    CVPixelBufferRetain(s); _antInCorso = YES; [m addCompletedHandler:^(id<MTLCommandBuffer> q) { [tieni removeAllObjects]; CVPixelBufferRelease(s); BOOL ok = q.status == MTLCommandBufferStatusCompleted; dispatch_async(self->_fila, ^{ self->_antInCorso = NO; if (!ok || self->_via) return; NSMutableData *d = [NSMutableData dataWithLength:(size_t)w * h * 4]; [t getBytes:d.mutableBytes bytesPerRow:w * 4 fromRegion:MTLRegionMake2D(0, 0, w, h) mipmapLevel:0]; int32_t z[2] = {w, h}; [self manda:E_ANTEPRIMA testa:z lunga:8 dati:d]; }); }]; [m commit];
}

// ---------------------------------------------------------------- video H.264

- (void)buttaVideo { if (_vt) { VTCompressionSessionInvalidate(_vt); CFRelease(_vt); } _vt = NULL; }
- (void)ritmo:(int)b { if (!_vt) return; VTSessionSetProperty(_vt, kVTCompressionPropertyKey_AverageBitRate, (__bridge CFTypeRef)@(b)); VTSessionSetProperty(_vt, kVTCompressionPropertyKey_DataRateLimits, (__bridge CFTypeRef)@[@(b / 8.0 * (_costante ? 1.15 : 1.5)), @1.0]); _bit = b; }
static void uscito(void *io, void *f, OSStatus st, VTEncodeInfoFlags fl, CMSampleBufferRef sb) { if (st || !sb) return; @autoreleasepool { [(__bridge PbMotore *)io uscito:sb id:(uint32_t)(uintptr_t)f]; } }
- (void)creaVideo:(int)bit {
    [self buttaVideo]; if (bit) _bit = bit; if (_w < 16 || _h < 16) return; NSDictionary *a = @{(id)kCVPixelBufferPixelFormatTypeKey: @(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange), (id)kCVPixelBufferMetalCompatibilityKey: @YES, (id)kCVPixelBufferIOSurfacePropertiesKey: @{}};
    OSStatus e = VTCompressionSessionCreate(NULL, _w, _h, kCMVideoCodecType_H264, NULL, (__bridge CFDictionaryRef)a, NULL, uscito, (__bridge void *)self, &_vt); if (e) { _vt = NULL; [self diario:[NSString stringWithFormat:@"codificatore: %d", (int)e]]; return; }
    void (^m)(CFStringRef, id) = ^(CFStringRef k, id v) { VTSessionSetProperty(self->_vt, k, (__bridge CFTypeRef)v); };
    m(kVTCompressionPropertyKey_RealTime, @YES); m(kVTCompressionPropertyKey_AllowFrameReordering, @NO); m(kVTCompressionPropertyKey_ProfileLevel, (__bridge id)kVTProfileLevel_H264_High_AutoLevel); m(kVTCompressionPropertyKey_ExpectedFrameRate, @(_fps));
    m(kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, @(_secChiave)); m(kVTCompressionPropertyKey_MaxKeyFrameInterval, @(MAX(1, (int)(_fps * _secChiave)))); [self ritmo:_bit];
    m(kVTCompressionPropertyKey_ColorPrimaries, (__bridge id)kCVImageBufferColorPrimaries_ITU_R_709_2); m(kVTCompressionPropertyKey_TransferFunction, (__bridge id)kCVImageBufferTransferFunction_ITU_R_709_2); m(kVTCompressionPropertyKey_YCbCrMatrix, (__bridge id)kCVImageBufferYCbCrMatrix_ITU_R_709_2);
    VTCompressionSessionPrepareToEncodeFrames(_vt); _chiave = YES; _testa = nil; _errori = 0;
}
- (void)codifica:(CVPixelBufferRef)b tempo:(int64_t)ns id:(uint32_t)id_ {
#ifdef PB_PROVA
    extern int pb_fatte; pb_fatte++; if (getenv("PB_SENZA")) return; // misura della memoria: il codificatore del simulatore lavora dentro al programma, quello dell'iPhone no
#endif
    if (!_vt || id_ != _id || CVPixelBufferGetWidth(b) != _w || CVPixelBufferGetHeight(b) != _h || ns <= _ultVideo) return; _ultVideo = ns; NSDictionary *o = _chiave ? @{(id)kVTEncodeFrameOptionKey_ForceKeyFrame: @YES} : nil; _chiave = NO;
    OSStatus e = VTCompressionSessionEncodeFrame(_vt, b, CMTimeMake(ns, 1000000000), kCMTimeInvalid, (__bridge CFDictionaryRef)o, (void *)(uintptr_t)id_, NULL); if (e) { if (++_errori % 30 == 1) [self diario:[NSString stringWithFormat:@"immagine non codificata: %d", (int)e]]; if (_errori == 1 || _errori % 60 == 0) { int q = _errori; [self creaVideo:0]; _errori = q; } } else _errori = 0;
}
// dal formato di Apple (lunghezza davanti) a quello di Android (00 00 00 01 davanti)
- (void)uscito:(CMSampleBufferRef)sb id:(uint32_t)id_ {
    CFArrayRef at = CMSampleBufferGetSampleAttachmentsArray(sb, false); BOOL chiave = YES; if (at && CFArrayGetCount(at)) { CFBooleanRef no = CFDictionaryGetValue(CFArrayGetValueAtIndex(at, 0), kCMSampleAttachmentKey_NotSync); chiave = !no || !CFBooleanGetValue(no); }
    static const uint8_t ini[4] = {0, 0, 0, 1};
    if (chiave) { CMFormatDescriptionRef f = CMSampleBufferGetFormatDescription(sb); NSMutableData *t = [NSMutableData new]; for (int i = 0; i < 2; i++) { const uint8_t *p; size_t n; if (!CMVideoFormatDescriptionGetH264ParameterSetAtIndex(f, i, &p, &n, NULL, NULL)) { [t appendBytes:ini length:4]; [t appendBytes:p length:n]; } } [self manda:E_TESTA testa:&id_ lunga:4 dati:t]; }
    CMBlockBufferRef bb = CMSampleBufferGetDataBuffer(sb); if (!bb) return; size_t n = CMBlockBufferGetDataLength(bb); NSMutableData *d = [NSMutableData dataWithLength:n]; uint8_t *p = d.mutableBytes; CMBlockBufferCopyDataBytes(bb, 0, n, p);
    for (size_t i = 0; i + 4 <= n;) { uint32_t q = (uint32_t)p[i] << 24 | p[i + 1] << 16 | p[i + 2] << 8 | p[i + 3]; memcpy(p + i, ini, 4); i += 4 + (size_t)q; }
    CMTime pt = CMSampleBufferGetPresentationTimeStamp(sb); int64_t ns = pt.timescale == 1000000000 ? pt.value : (int64_t)(CMTimeGetSeconds(pt) * 1e9); uint8_t h[13]; memcpy(h, &id_, 4); memcpy(h + 4, &ns, 8); h[12] = chiave; [self manda:E_VIDEO testa:h lunga:13 dati:d];
}
- (void)dealloc { if (_cache) CFRelease(_cache); if (_tra) CFRelease(_tra); if (_rot) CFRelease(_rot); }
@end
