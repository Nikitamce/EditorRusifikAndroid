package ru.aaeditor.core;

/** Число аргументов (u16) у управляющих команд скрипта. Выведено статистически по всем 443 скриптам AAI2. */
final class Opcodes {
    private static final byte[] ARGS = new byte[0x400];
    private static final String TABLE =
            "e040:0 e041:0 e042:0 e043:0 e04c:0 e04d:0 e050:1 e080:1 e081:1 e091:4 e0b0:8 e100:1 e101:2 e102:0 e1" +
            "04:0 e106:0 e107:1 e108:1 e10d:3 e10e:0 e10f:2 e110:2 e111:6 e112:1 e113:3 e114:5 e115:1 e116:2 e117" +
            ":4 e118:2 e119:2 e11a:1 e11b:2 e11c:1 e11d:2 e11e:0 e11f:5 e120:2 e121:0 e122:3 e123:4 e124:1 e125:2" +
            " e126:0 e127:0 e128:2 e129:0 e12a:1 e12b:0 e12c:2 e12d:2 e12e:4 e12f:2 e131:1 e132:1 e133:7 e134:1 e" +
            "135:3 e137:2 e13a:6 e13b:6 e13c:6 e13d:6 e13e:1 e13f:7 e140:7 e141:4 e142:4 e143:0 e144:1 e145:3 e14" +
            "6:2 e147:2 e148:2 e149:0 e14a:3 e14b:1 e14c:3 e14d:1 e14e:2 e14f:0 e150:2 e151:3 e152:3 e153:2 e154:" +
            "0 e155:3 e156:4 e157:3 e158:1 e159:1 e15a:1 e15b:3 e15c:2 e15d:3 e15e:4 e15f:2 e160:1 e161:2 e162:1 " +
            "e163:2 e164:2 e165:2 e166:0 e167:4 e168:2 e169:1 e16a:1 e16b:2 e16c:3 e16d:1 e16e:1 e16f:4 e171:0 e1" +
            "72:2 e173:1 e174:2 e175:3 e176:2 e177:2 e178:2 e179:2 e17a:3 e17b:0 e17c:0 e17d:0 e17e:4 e17f:2 e180" +
            ":1 e181:0 e182:2 e183:1 e184:1 e185:1 e186:0 e187:2 e188:2 e189:2 e18b:2 e18d:2 e18f:0 e191:0 e192:2" +
            " e193:2 e194:0 e195:1 e196:1 e197:0 e198:2 e199:1 e19a:0 e19b:0 e19c:0 e19d:1 e19e:0 e19f:2 e1a0:1 e" +
            "1a1:2 e1a2:1 e1a3:2 e1a5:3 e1a6:5 e1a7:0 e1a8:2 e1a9:0 e1aa:3 e1ab:1 e1ac:1 e1ad:8 e1ae:0 e1af:1 e1b" +
            "0:2 e1b2:2 e1b3:4 e1b7:2 e1b8:2 e1b9:1 e1ba:0 e1bb:0 e1bc:2 e1bd:3 e1be:3 e1c0:1 e1c1:1 e1c2:1 e1c3:" +
            "0 e1c4:0 e1c6:1 e1c9:3 e1cb:3 e1cc:1 e1cd:0 e1ce:1 e1cf:0 e1d0:2 e1d1:0 e1d2:0 e1d3:0 e1d5:0 e1d9:0 " +
            "e1da:0 e1db:0 e1dc:4 e1dd:2 e1de:0 e1df:2 e1e0:0 e1e2:3 e1e3:0 e1e4:2 e1e5:3 e1e6:1 e1e7:0 e1e8:2 e1" +
            "e9:1 e1ea:2 e1eb:0 e1ec:2 e1ed:2 e1ee:2 e1ef:0 e1f0:0 e1f1:1 e1f2:1 e1f3:1 e1f4:1 e1f7:0 e1f8:0 e1f9" +
            ":1 e1fa:4 e1fb:1 e1fc:0 e1fd:4 e1fe:0 e1ff:0 e200:4 e201:1 e202:0 e203:0 e204:0 e205:1 e206:0 e208:4" +
            " e209:0 e20a:4 e20b:1 e20c:1 e20d:0 e20e:1 e20f:0 e210:0 e211:1 e212:0 e213:0 e214:2 e215:1 e216:4 e" +
            "217:1 e218:5 e219:6 e21a:7 e21b:8 e21c:0 e21d:1 e21e:1 e21f:1 e220:1 e221:0 e222:3 e224:1 e225:0 e22" +
            "6:0 e227:0 e228:0 e229:0 e22a:0 e22b:1 e22c:0 e22d:2 e22e:1 e22f:0 e230:0 e231:0 e232:0 e233:0 e234:" +
            "0 e235:1 e236:1 e23d:0 e23e:2 e23f:1 e240:0 e241:0 e242:2 e243:3 e244:1 e245:1 e246:0 e247:0 e248:0 " +
            "e249:0 e24a:0 e24b:2 e24c:1 e24d:1 e24e:0 e24f:2 e250:1 e251:1 e252:0 e254:4 e255:5 e256:2 e257:2 e2" +
            "5a:0 e25b:0 e25d:1 e25e:1 e25f:2 e260:4 e261:2 e262:2 e263:2 e264:1 e265:1 e267:1 e268:3 e269:4 e26a" +
            ":0 e26b:1 e280:0 e281:0 e282:0 e283:0 e284:0 e285:0 e2bd:1 e2be:1 e2bf:1";

    static {
        java.util.Arrays.fill(ARGS, (byte) -1);
        for (String p : TABLE.split(" ")) {
            int c = p.indexOf(':');
            ARGS[Integer.parseInt(p.substring(0, c), 16) - 0xE000] = Byte.parseByte(p.substring(c + 1));
        }
    }

    static boolean isCommand(int w) { return w >= 0xE000 && w < 0xE400; }
    static boolean known(int w) { return isCommand(w) && ARGS[w - 0xE000] >= 0; }
    static int args(int w) { return Math.max(0, ARGS[w - 0xE000]); }
    /** Команды, которые отделяют одно окно текста от другого; внутри блока их не бывает. */
    static boolean isBreak(int w) { return w == 0xE100 || w == 0xE101 || w == 0xE102 || w == 0xE104 || w == 0xE106; }

    private Opcodes() {}
}
