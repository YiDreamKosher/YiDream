import { Adb, AdbDaemonTransport } from '@yume-chan/adb';
import AdbWebCredentialStore from '@yume-chan/adb-credential-web';
import { AdbDaemonWebUsbDevice, AdbDaemonWebUsbDeviceManager } from '@yume-chan/adb-daemon-webusb';
import { PackageManager } from '@yume-chan/android-bin';
import { APP_PACKAGE, getOfficialApk, includesYiDream, supportsQin } from './qin-public-release.js';

const messages = {
  fr: {
    unsupported: 'Pour installer par USB, ouvrez cette page sur un ordinateur avec Chrome ou Edge et un câble de données.',
    idle: 'Connectez votre Qin pour vérifier le modèle.',
    select: 'Choisissez le Qin dans la fenêtre USB.',
    trust: 'Déverrouillez le Qin et autorisez le débogage USB sur son écran.',
    noDevice: 'Aucun téléphone sélectionné. Vérifiez le câble puis réessayez.',
    busy: 'Le téléphone est utilisé par un autre outil. Fermez-le puis réessayez.',
    other: 'Cet aperçu propose le transfert USB uniquement pour le Qin F21 Pro sous Android 8 ou plus récent.',
    existing: 'YiDream est déjà installé. Ouvrez-le sur le téléphone pour vérifier son compte et sa configuration.',
    ready: 'Téléphone prêt. Vous pouvez installer l’application.',
    verify: 'Vérification du fichier YiDream officiel…',
    transfer: 'Installation en cours. Laissez le câble branché.',
    installed: 'YiDream est installé. Ouvrez l’application. Le filtre demande encore l’approbation d’un administrateur.',
    lost: 'La connexion USB a été coupée. Rebranchez le téléphone et reconnectez-le.',
    error: 'La connexion n’a pas abouti. Vérifiez le câble et l’autorisation sur le téléphone, puis réessayez.',
    fileError: 'Le fichier officiel n’a pas pu être vérifié. L’installation n’a pas démarré.',
    installError: 'L’installation n’a pas été confirmée. Vérifiez sur le téléphone avant de réessayer.'
  },
  en: {
    unsupported: 'For USB installation, open this page in Chrome or Edge on a computer and use a data cable.',
    idle: 'Connect your Qin to check its model.',
    select: 'Select the Qin in the USB chooser.',
    trust: 'Unlock the Qin and allow USB debugging on its screen.',
    noDevice: 'No phone selected. Check the cable and try again.',
    busy: 'Another tool is using the phone. Close it and try again.',
    other: 'This preview supports USB transfer on the Qin F21 Pro with Android 8 or newer.',
    existing: 'YiDream is already installed. Open it on the phone to check the account and configuration.',
    ready: 'Phone ready. You can install the app.',
    verify: 'Verifying the official YiDream file…',
    transfer: 'Installing. Keep the cable connected.',
    installed: 'YiDream is installed. Open the app. The filter still requires administrator approval.',
    lost: 'The USB connection was lost. Plug the phone in and connect again.',
    error: 'Connection failed. Check the cable and the permission on the phone, then try again.',
    fileError: 'The official file could not be verified. Installation did not start.',
    installError: 'Installation was not confirmed. Check the phone before trying again.'
  },
  he: {
    unsupported: 'להתקנה באמצעות USB, פתחו את הדף ב-Chrome או Edge במחשב והשתמשו בכבל נתונים.',
    idle: 'חברו את מכשיר ה-Qin כדי לבדוק את הדגם.',
    select: 'בחרו את מכשיר ה-Qin בחלון ה-USB.',
    trust: 'פתחו את נעילת המכשיר ואשרו איתור באגים באמצעות USB על המסך שלו.',
    noDevice: 'לא נבחר מכשיר. בדקו את הכבל ונסו שוב.',
    busy: 'כלי אחר משתמש במכשיר. סגרו אותו ונסו שוב.',
    other: 'ההתקנה באמצעות USB בגרסת הניסיון זמינה ל-Qin F21 Pro עם Android 8 ואילך.',
    existing: 'YiDream כבר מותקנת. פתחו אותה במכשיר כדי לבדוק את החשבון וההגדרות.',
    ready: 'המכשיר מוכן. אפשר להתקין את האפליקציה.',
    verify: 'מתבצעת בדיקה של הקובץ הרשמי של YiDream…',
    transfer: 'ההתקנה מתבצעת. השאירו את הכבל מחובר.',
    installed: 'YiDream הותקנה. פתחו את האפליקציה. הפעלת הסינון עדיין דורשת אישור מנהל.',
    lost: 'חיבור ה-USB נותק. חברו את המכשיר והתחברו מחדש.',
    error: 'החיבור נכשל. בדקו את הכבל ואת האישור במכשיר ונסו שוב.',
    fileError: 'לא ניתן היה לאמת את הקובץ הרשמי. ההתקנה טרם התחילה.',
    installError: 'ההתקנה לא אושרה. בדקו את המכשיר לפני ניסיון נוסף.'
  },
  yi: {
    unsupported: 'פֿאַר USB־אינסטאַלאַציע, עפֿנט דעם בלאַט אין Chrome אָדער Edge אויף אַ קאָמפּיוטער און ניצט אַ דאַטן־קאַבל.',
    idle: 'פֿאַרבינדט דעם Qin צו קאָנטראָלירן דעם מאָדעל.',
    select: 'קלײַבט דעם Qin אין דעם USB־פֿענצטער.',
    trust: 'שליסט אויף דעם Qin און באַשטעטיקט USB־דעבאַגינג אויפֿן טעלעפֿאָן.',
    noDevice: 'קיין טעלעפֿאָן איז נישט אויסגעקליבן. קאָנטראָלירט דעם קאַבל און פּרוּווט ווידער.',
    busy: 'אַן אַנדער פּראָגראַם ניצט דעם טעלעפֿאָן. מאַכט זי צו און פּרוּווט ווידער.',
    other: 'די פּרוּוו־אינסטאַלאַציע דורך USB איז פֿאַר Qin F21 Pro מיט Android 8 אָדער נײַער.',
    existing: 'YiDream איז שוין אינסטאַלירט. עפֿנט די אַפּ צו קאָנטראָלירן דעם חשבון און די אײַנשטעלונגען.',
    ready: 'דער טעלעפֿאָן איז גרייט. איר קענט אינסטאַלירן די אַפּ.',
    verify: 'מע קאָנטראָלירט די אָפֿיציעלע YiDream־טעקע…',
    transfer: 'מע אינסטאַלירט די אַפּ. לאָזט דעם קאַבל פֿאַרבונדן.',
    installed: 'YiDream איז אינסטאַלירט. עפֿנט די אַפּ. דער פֿילטער דאַרף נאָך אַן אַדמיניסטראַטאָרס באַשטעטיקונג.',
    lost: 'די USB־פֿאַרבינדונג איז אָפּגעריסן. פֿאַרבינדט דעם טעלעפֿאָן ווידער.',
    error: 'די פֿאַרבינדונג איז נישט געלונגען. קאָנטראָלירט דעם קאַבל און די דערלויבעניש אויפֿן טעלעפֿאָן.',
    fileError: 'מע האָט נישט געקענט קאָנטראָלירן די אָפֿיציעלע טעקע. די אינסטאַלאַציע האָט זיך נישט אָנגעהויבן.',
    installError: 'די אינסטאַלאַציע איז נישט באַשטעטיקט. קאָנטראָלירט דעם טעלעפֿאָן איידער איר פּרוּווט ווידער.'
  }
};

const connect = document.getElementById('usb-connect');
const install = document.getElementById('usb-install-app');
const disconnect = document.getElementById('usb-disconnect');
const consent = document.getElementById('usb-consent');
const deviceLabel = document.getElementById('usb-device');
const status = document.getElementById('usb-status');
const manager = AdbDaemonWebUsbDeviceManager.BROWSER;
const supported = Boolean(manager && isSecureContext && globalThis.crypto?.subtle);

let session;
let pending = false;
let notice = supported ? 'idle' : 'unsupported';
const credentialStore = supported ? new AdbWebCredentialStore('YiDream Qin Essentiel') : undefined;

function render() {
  status.textContent = (messages[document.documentElement.lang] || messages.fr)[notice];
  connect.hidden = !supported || Boolean(session);
  connect.disabled = pending || !consent.checked;
  install.hidden = !session?.ready;
  install.disabled = pending || !consent.checked;
  disconnect.hidden = !session?.adb;
  disconnect.disabled = pending;
  consent.disabled = pending || Boolean(session);
  deviceLabel.textContent = session?.model || '';
  deviceLabel.hidden = !session?.model;
}

function show(next) {
  notice = next;
  render();
}

async function release(target) {
  if (target === session) session = undefined;
  target.download?.abort();
  try {
    if (target.adb) await target.adb.close();
    else if (target.connection) await target.device.raw.close();
  } catch {
    // A physical disconnect can close the USB handle before the UI does.
  }
}

function requireConnected(target) {
  if (target !== session || !target.device.raw.opened) throw new Error('USB disconnected');
  return target.adb;
}

async function packagePresent(target, includeHidden) {
  const shell = requireConnected(target).subprocess.shellProtocol;
  if (!shell) throw new Error('Package status unavailable');
  const args = ['pm', 'list', 'packages', ...(includeHidden ? ['-u'] : []), APP_PACKAGE];
  const { stdout, exitCode } = await shell.spawnWaitText(args);
  requireConnected(target);
  if (exitCode !== 0) throw new Error('Package status unavailable');
  return includesYiDream(stdout);
}

connect.addEventListener('click', async () => {
  if (!supported || pending || session || !consent.checked) return;
  pending = true;
  const target = {};
  session = target;
  show('select');
  let timeout;
  try {
    // The chooser must run during this click, before asynchronous downloads.
    target.device = await manager.requestDevice();
    if (!target.device) {
      await release(target);
      show('noDevice');
      return;
    }
    show('trust');
    const authenticate = async () => {
      const connection = await target.device.connect();
      target.connection = connection;
      if (target !== session) {
        await target.device.raw.close();
        throw new Error('Connection expired');
      }
      const transport = await AdbDaemonTransport.authenticate({
        serial: target.device.serial, connection, credentialStore, readTimeLimit: 30_000
      });
      return new Adb(transport);
    };
    const opening = authenticate();
    opening.then(adb => {
      if (target !== session) return adb.close();
    }).catch(() => {});
    target.adb = await Promise.race([
      opening,
      new Promise((_, reject) => {
        timeout = setTimeout(() => reject(new Error('Authorisation timed out')), 45_000);
      })
    ]);
    clearTimeout(timeout);
    target.adb.disconnected.then(onLost, onLost);
    function onLost() {
      if (target !== session) return;
      void release(target);
      show('lost');
    }
    const adb = requireConnected(target);
    const [model, sdk] = await Promise.all([adb.getProp('ro.product.model'), adb.getProp('ro.build.version.sdk')]);
    requireConnected(target);
    target.model = model.trim().slice(0, 80);
    if (!supportsQin(model, sdk)) {
      show('other');
      return;
    }
    target.ready = !(await packagePresent(target, true));
    show(target.ready ? 'ready' : 'existing');
  } catch (error) {
    const lost = target !== session;
    await release(target);
    if (!lost) show(error instanceof AdbDaemonWebUsbDevice.DeviceBusyError ? 'busy' : 'error');
  } finally {
    clearTimeout(timeout);
    pending = false;
    render();
  }
});

install.addEventListener('click', async () => {
  const target = session;
  if (pending || !target?.ready || !consent.checked) return;
  pending = true;
  show('verify');
  const controller = new AbortController();
  target.download = controller;
  const timeout = setTimeout(() => controller.abort(), 60_000);
  let action = 'fileError';
  try {
    requireConnected(target);
    const apk = await getOfficialApk(location.href, controller.signal);
    action = 'installError';
    if (await packagePresent(target, true)) {
      target.ready = false;
      show('existing');
      return;
    }
    const adb = requireConnected(target);
    show('transfer');
    await new PackageManager(adb).installStream(apk.size, apk.stream());
    if (!(await packagePresent(target, false))) throw new Error('Installation not found');
    target.ready = false;
    show('installed');
  } catch {
    if (target === session) show(action);
  } finally {
    clearTimeout(timeout);
    target.download = undefined;
    pending = false;
    render();
  }
});

disconnect.addEventListener('click', async () => {
  if (pending || !session) return;
  pending = true;
  await release(session);
  pending = false;
  show('idle');
});

consent.addEventListener('change', render);
document.addEventListener('yidream:guide-language', render);
document.getElementById('usb-consent-group').hidden = !supported;
render();
