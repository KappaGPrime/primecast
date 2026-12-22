// Lettore di YouTube per l'app («Alert dalla cassa»): video sempre visibile, comandi dall'app.
// L'app ascolta window.PB (interfaccia Android) per sapere quando il video parte, a che punto è e quando finisce.
export const YT_PLAYER_HTML = `<!DOCTYPE html>
<html lang="it"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="strict-origin-when-cross-origin">
<title>Video</title>
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{position:absolute;inset:0;width:100%;height:100%}</style>
</head><body><div id="p"></div>
<script>
var B = window.PB || { onState: function(){}, onTime: function(){}, onError: function(){} };
var player, timer;
function onYouTubeIframeAPIReady() {
  player = new YT.Player('p', {
    width: '100%', height: '100%', videoId: '__V__',
    playerVars: { autoplay: 1, playsinline: 1, start: __T__, rel: 0, modestbranding: 1, fs: 0,
      origin: location.origin },
    events: {
      onReady: function (e) { e.target.playVideo(); },
      onStateChange: function (e) {
        B.onState(e.data);
        clearInterval(timer);
        if (e.data === 1) timer = setInterval(function () {
          try { B.onTime(player.getCurrentTime(), player.getDuration(), player.getVideoData().title || ''); } catch (x) {}
        }, 500);
      },
      onError: function (e) { B.onError(e.data); }
    }
  });
}
function pbVolume(v) { try { player.setVolume(v); } catch (x) {} }
function pbStop() { try { player.stopVideo(); } catch (x) {} }
</script>
<script src="https://www.youtube.com/iframe_api"></script>
</body></html>`;
