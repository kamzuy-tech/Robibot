package com.robi.bot

import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/** Server web mini (LAN): kamera live, joystick, bicara lewat robot, log pengawasan. Dilindungi PIN. */
class RobiServer(port: Int, private val ctl: RobotController) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        val p = session.parameters
        fun a(n: String): String? = p[n]?.firstOrNull()

        if (a("k") != ctl.st.webPin) {
            return newFixedLengthResponse(
                Response.Status.FORBIDDEN, "text/plain",
                "PIN salah. Buka alamat dengan ?k=PIN (lihat menu pengaturan di HP robot)."
            )
        }
        return when (session.uri) {
            "/" -> newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", PAGE)

            "/stream.mjpg" -> newChunkedResponse(
                Response.Status.OK, "multipart/x-mixed-replace; boundary=frame", MjpegStream(ctl.vision)
            ).also { it.addHeader("Cache-Control", "no-store") }

            "/snap.jpg" -> {
                val j = ctl.vision.snapshot()
                if (j == null) notFound()
                else newFixedLengthResponse(Response.Status.OK, "image/jpeg", ByteArrayInputStream(j), j.size.toLong())
            }

            "/event" -> {
                val e = ctl.events.firstOrNull { it.file == a("f") }
                val f = e?.let { File(ctl.eventsDir, it.file) }
                if (f == null || !f.exists()) notFound()
                else newFixedLengthResponse(Response.Status.OK, "image/jpeg", f.inputStream(), f.length())
            }

            "/api/status" -> json(ctl.statusJson().toString())

            "/api/drive" -> {
                ctl.webDrive(a("l")?.toIntOrNull() ?: 0, a("r")?.toIntOrNull() ?: 0)
                json("{\"ok\":true}")
            }
            "/api/say" -> { a("t")?.let { ctl.webSay(it) }; json("{\"ok\":true}") }
            "/api/emotion" -> { a("e")?.let { ctl.webEmotion(it) }; json("{\"ok\":true}") }
            "/api/cmd" -> { a("c")?.let { ctl.webCommand(it) }; json("{\"ok\":true}") }

            else -> notFound()
        }
    }

    private fun json(s: String) = newFixedLengthResponse(Response.Status.OK, "application/json", s)

    private fun notFound() = newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "404")

    /** Aliran MJPEG: blok sampai ada frame baru. Jangan pernah mengembalikan <= 0 sebelum selesai. */
    private class MjpegStream(private val vision: VisionPipeline) : InputStream() {
        private var buf = ByteArray(0)
        private var pos = 0
        private var seq = -1L
        private var waitedMs = 0
        @Volatile private var closed = false

        init { vision.viewers.incrementAndGet() }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            var idleMs = 0
            while (pos >= buf.size) {
                if (closed) return -1
                val jpg = vision.lastJpeg
                if (jpg != null && (vision.frameSeq != seq || waitedMs >= 4000)) {
                    seq = vision.frameSeq
                    waitedMs = 0
                    idleMs = 0
                    val head = ("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + jpg.size + "\r\n\r\n").toByteArray()
                    buf = head + jpg + "\r\n".toByteArray()
                    pos = 0
                } else {
                    Thread.sleep(25)
                    waitedMs += 25
                    if (jpg == null) {
                        idleMs += 25
                        if (idleMs > 10_000) return -1   // kamera tidak aktif
                    }
                }
            }
            val n = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, n)
            pos += n
            return n
        }

        override fun close() {
            if (!closed) {
                closed = true
                vision.viewers.decrementAndGet()
            }
            super.close()
        }
    }

    companion object {
        private const val PAGE = """<!doctype html><html lang="id"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no">
<title>Robi Console</title>
<style>
:root{--c:#00e5ff;--bg:#03060d;--p:#0a1220;--l:#1b4b6b}
*{box-sizing:border-box;-webkit-user-select:none;user-select:none;touch-action:manipulation}
body{margin:0;background:var(--bg);color:#cfefff;font:14px/1.4 system-ui,sans-serif}
header{display:flex;justify-content:space-between;padding:10px 14px;border-bottom:1px solid #12304a;color:var(--c);letter-spacing:.15em}
#cam{width:100%;max-height:58vh;object-fit:contain;background:#000;display:block;border-bottom:1px solid #12304a}
.row{display:flex;gap:8px;padding:10px;flex-wrap:wrap}
button{flex:1;min-width:84px;padding:12px;background:var(--p);color:var(--c);border:1px solid var(--l);border-radius:10px;font-size:14px}
button.on{background:#06384a;box-shadow:0 0 12px var(--c)}
#pad{width:220px;height:220px;border-radius:50%;border:2px solid var(--l);margin:6px auto;position:relative;background:radial-gradient(#0c2236,#050b14);touch-action:none}
#knob{width:70px;height:70px;border-radius:50%;background:var(--c);opacity:.85;position:absolute;left:75px;top:75px;box-shadow:0 0 20px var(--c)}
input{flex:3;min-width:140px;padding:12px;background:var(--p);color:#fff;border:1px solid var(--l);border-radius:10px;-webkit-user-select:text;user-select:text}
#st,#ev{padding:6px 14px;font-family:monospace;font-size:12px;color:#7fb9d4}
a{color:var(--c)}
</style></head><body>
<header><span>ROBI // CONSOLE</span><span id="dot">&#9679;</span></header>
<img id="cam" alt="kamera">
<div class="row"><button id="bf">Ikuti aku</button><button id="bs">Berhenti</button><button id="bw">Pengawasan</button></div>
<div id="pad"><div id="knob"></div></div>
<div class="row"><input id="msg" placeholder="Ketik pesan agar robot mengucapkannya"><button id="send">Ucapkan</button></div>
<div class="row"><button data-e="happy">&#128512;</button><button data-e="sad">&#128546;</button><button data-e="angry">&#128544;</button><button data-e="love">&#128525;</button><button data-e="surprised">&#128558;</button></div>
<div id="st"></div><div id="ev"></div>
<script>
var K=new URLSearchParams(location.search).get('k')||'';
function q(p){return fetch(p+(p.indexOf('?')<0?'?':'&')+'k='+encodeURIComponent(K)).then(function(r){return r.json()}).catch(function(){return null})}
document.getElementById('cam').src='/stream.mjpg?k='+encodeURIComponent(K);
var bf=document.getElementById('bf'),bs=document.getElementById('bs'),bw=document.getElementById('bw');
bf.onclick=function(){q('/api/cmd?c='+(bf.className=='on'?'stop':'follow'))};
bs.onclick=function(){q('/api/cmd?c=stop')};
bw.onclick=function(){q('/api/cmd?c='+(bw.className=='on'?'watch_off':'watch_on'))};
document.getElementById('send').onclick=function(){var m=document.getElementById('msg');if(m.value){q('/api/say?t='+encodeURIComponent(m.value));m.value=''}};
var eb=document.querySelectorAll('[data-e]');
for(var i=0;i<eb.length;i++){(function(b){b.onclick=function(){q('/api/emotion?e='+b.getAttribute('data-e'))}})(eb[i])}
var pad=document.getElementById('pad'),kn=document.getElementById('knob'),act=false,L=0,R=0,tm=null;
function mv(e){var b=pad.getBoundingClientRect();var x=(e.clientX-b.left-b.width/2)/(b.width/2),y=(e.clientY-b.top-b.height/2)/(b.height/2);var m=Math.sqrt(x*x+y*y);if(m>1){x/=m;y/=m}
kn.style.left=(75+x*75)+'px';kn.style.top=(75+y*75)+'px';
var f=-y*100,t=x*60;L=Math.round(Math.max(-100,Math.min(100,f+t)));R=Math.round(Math.max(-100,Math.min(100,f-t)))}
pad.addEventListener('pointerdown',function(e){act=true;pad.setPointerCapture(e.pointerId);mv(e);if(!tm)tm=setInterval(function(){q('/api/drive?l='+L+'&r='+R)},150)});
pad.addEventListener('pointermove',function(e){if(act)mv(e)});
function up(){act=false;L=0;R=0;kn.style.left='75px';kn.style.top='75px';q('/api/drive?l=0&r=0');if(tm){clearInterval(tm);tm=null}}
pad.addEventListener('pointerup',up);pad.addEventListener('pointercancel',up);
function poll(){q('/api/status').then(function(s){var d=document.getElementById('dot');if(!s){d.style.color='#f44';return}d.style.color='#4f8';
document.getElementById('st').textContent='USB '+(s.usb?'OK':'--')+' | JARAK '+(s.dist>=0&&s.dist<999?s.dist+' cm':'--')+' | BAT '+s.bat+'% | MODE '+s.mode;
bw.className=s.watch?'on':'';bf.className=s.follow?'on':'';
var h='';for(var i=0;i<s.events.length;i++){var e=s.events[i];h+='<div>'+e.t+' gerakan <a target="_blank" href="/event?f='+e.f+'&k='+encodeURIComponent(K)+'">foto</a></div>'}
document.getElementById('ev').innerHTML=h?('LOG PENGAWASAN'+h):''})}
setInterval(poll,1000);poll();
</script></body></html>"""
    }
}
