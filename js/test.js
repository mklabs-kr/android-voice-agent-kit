// The pitch steps on made-up voices: a rising end, a falling one, a flat one, and a low voice whose lowest tone a call
// microphone dropped. Run: node js/test.js
'use strict';
const P = require('./pitch-end.js');
let bad = 0;
const ok = (name, cond, shown) => { console.log((cond ? 'ok   ' : 'FAIL ') + name + (cond ? '' : '  ' + JSON.stringify(shown))); if (!cond) bad++; };
const up = P.endShape(P.voice(160, 260)), down = P.endShape(P.voice(160, 110)), flat = P.endShape(P.voice(200, 200));
ok('a rising end reads as up', up && up.high > 3 && up.rise > 2 && up.slope > 0.5 && Math.abs(up.baseHz - 160) < 12, up);
ok('a falling end reads as down', down && down.high < -2 && down.rise < -1 && down.slope < 0, down);
ok('a flat end is neither', flat && Math.abs(flat.high) < 1.5 && Math.abs(flat.rise) < 1.5, flat);
const lowUp = P.endShape(P.voice(110, 170, { narrow: true, noise: 0.01 })), lowDown = P.endShape(P.voice(120, 85, { narrow: true, noise: 0.01 }));
ok('a low voice through a call microphone\'s band reads the same way', lowUp && lowUp.high > 3 && lowDown && lowDown.high < -2, [lowUp, lowDown]);
const thin = P.endShape(P.voice(110, 85, { thin: true }));
ok('a low voice without its lowest tone is not read an octave up', thin && Math.abs(thin.baseHz - 110) < 12 && thin.high < -2, thin);
ok('quiet gives nothing', P.endShape(new Float32Array(32000)) === null && P.endShape(new Float32Array(100)) === null, null);
ok('the quiet after the last window is told', up.quietMs >= 100 && up.quietMs <= 300, up.quietMs);
console.log(bad ? bad + ' failed' : 'all passed');
process.exit(bad ? 1 : 0);
