import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

a = '{http://schemas.android.com/apk/res/android}'
MAIN = 'cz.cartkit.app.MainActivity'
WIDGET = 'cz.cartkit.app.lists.widget.'
SHARE = 'cz.cartkit.app.lists.ListShareProvider'
JOB = 'androidx.work.impl.background.systemjob.SystemJobService'
REMOTE = 'androidx.glance.appwidget.GlanceRemoteViewsService'
DIAGNOSTICS = 'androidx.work.impl.diagnostics.DiagnosticsReceiver'


def intent_filter(action, category=None, mime=None):
    nodes = [('action', ((a + 'name', action),))]
    if category:
        nodes.append(('category', ((a + 'name', category),)))
    if mime:
        nodes.append(('data', ((a + 'mimeType', mime),)))
    return tuple(nodes)


# Kind, exported, permission and the complete list of filters (including multiplicity).
components = {
    MAIN: ('activity', 'true', None, [
        intent_filter('android.intent.action.MAIN', 'android.intent.category.LAUNCHER'),
        intent_filter('android.intent.action.SEND', 'android.intent.category.DEFAULT', 'text/plain'),
        intent_filter('android.intent.action.SEND', 'android.intent.category.DEFAULT', 'image/*'),
    ]),
    WIDGET + 'ListWidgetConfigActivity': ('activity', 'true', None, [
        intent_filter('android.appwidget.action.APPWIDGET_CONFIGURE'),
    ]),
    WIDGET + 'ListWidgetReceiver': ('receiver', 'false', None, [
        intent_filter('android.appwidget.action.APPWIDGET_UPDATE'),
    ]),
    WIDGET + 'ListItemReceiver': ('receiver', 'false', None, []),
    SHARE: ('provider', 'false', None, []),
    JOB: ('service', 'true', 'android.permission.BIND_JOB_SERVICE', []),
    REMOTE: ('service', 'true', 'android.permission.BIND_REMOTEVIEWS', []),
    # M6 (10)
    'cz.cartkit.app.tile.CardTileService': ('service', 'true', 'android.permission.BIND_QUICK_SETTINGS_TILE', [
        intent_filter('android.service.quicksettings.action.QS_TILE'),
    ]),
    **{'cz.cartkit.app.cards.widget.' + name: ('activity', 'true', None, [
        intent_filter('android.appwidget.action.APPWIDGET_CONFIGURE'),
    ]) for name in ('CardWidgetConfigActivity', 'FavoriteCardsConfigActivity')},
    **{'cz.cartkit.app.cards.widget.' + name: ('receiver', 'false', None, [
        intent_filter('android.appwidget.action.APPWIDGET_UPDATE'),
    ]) for name in ('CardWidgetReceiver', 'FavoriteCardsWidgetReceiver')},
    # M7 (11)
    'cz.cartkit.app.reminders.ReminderReceiver': ('receiver', 'false', None, []),
    'cz.cartkit.app.reminders.ReminderSystemReceiver': ('receiver', 'false', None, [
        tuple(sorted(intent_filter('android.intent.action.' + action)[0] for action in
                     ('BOOT_COMPLETED', 'MY_PACKAGE_REPLACED', 'TIME_SET', 'TIMEZONE_CHANGED'))),
    ]),
}


def check_components(app, app_id, variant):
    seen = set()
    for node in app:
        name = node.get(a + 'name')
        exported = node.get(a + 'exported')
        filters = node.findall('intent-filter')
        if name == DIAGNOSTICS:
            raise SystemExit(f"{variant}: DiagnosticsReceiver must be removed")
        if exported not in (None, 'true', 'false') or (filters and exported is None):
            raise SystemExit(f"{variant}: ambiguous exported value on {name}")
        if name not in components:
            if exported == 'true':
                raise SystemExit(f"{variant}: unexpected exported component {name}")
            continue
        kind, expected_export, permission, allowed = components[name]
        if (name in seen or node.tag != kind or exported != expected_export
                or node.get(a + 'permission') != permission):
            raise SystemExit(f"{variant}: unexpected declaration or protection for {name}")
        seen.add(name)
        # M7 (11): the database is in credential-protected storage.
        if name.startswith('cz.cartkit.app.reminders.') and (
                node.get(a + 'directBootAware', app.get(a + 'directBootAware', 'false')) != 'false'):
            raise SystemExit(f"{variant}: {name} must wait for unlock")
        actual = []
        for group in filters:
            if group.attrib or any(len(child) for child in group):
                raise SystemExit(f"{variant}: unexpected filter attributes or nested elements on {name}")
            actual.append(tuple(sorted((child.tag, tuple(sorted(child.attrib.items()))) for child in group)))
        if sorted(actual) != sorted(allowed):
            raise SystemExit(f"{variant}: unexpected intent filters for {name}")
        if name == MAIN and node.get(a + 'launchMode') not in ('singleTop', '1', '0x1'):
            raise SystemExit(f"{variant}: MainActivity must use singleTop")
        if name == MAIN:
            if any(a + key in node.attrib for key in ('showWhenLocked', 'turnScreenOn')):
                raise SystemExit(f"{variant}: MainActivity lock screen flags must be absent")
            shortcuts = [m for m in node.findall('meta-data') if m.get(a + 'name') == 'android.app.shortcuts']
            if len(shortcuts) != 1 or not shortcuts[0].get(a + 'resource'):
                raise SystemExit(f"{variant}: missing or ambiguous MainActivity shortcuts resource")
        if name == SHARE and (node.get(a + 'authorities') != app_id + '.share'
                              or node.get(a + 'grantUriPermissions') != 'true'):
            raise SystemExit(f"{variant}: unexpected sharing provider settings")
    if seen != set(components):
        raise SystemExit(f"{variant}: missing components {sorted(set(components) - seen)}")


if len(sys.argv) < 2:
    raise SystemExit("usage: check_manifest.py PACKAGED_MANIFEST.xml [...]")
for path in sys.argv[1:]:
    variant = Path(path).stem
    root = ET.parse(path).getroot()
    if root.find('.//queries') is not None:
        raise SystemExit(f"{variant}: unexpected <queries>")
    app_id = root.get('package')
    if not app_id:
        raise SystemExit(f"{variant}: missing application ID in packaged manifest")
    permission = f"{app_id}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    declarations = [n for n in root if n.tag.startswith('permission')]
    if (len(declarations) != 1 or declarations[0].tag != 'permission'
            or declarations[0].get(a + 'name') != permission
            or not re.fullmatch(r'signature|2|0x0*2', declarations[0].get(a + 'protectionLevel', ''))):
        raise SystemExit(f"{variant}: expected exactly one signature permission named {permission}")
    requests = [n for n in root if n.tag.startswith('uses-permission')]
    expected = {permission, 'android.permission.CAMERA', 'android.permission.INTERNET'}
    # M7 (11)
    expected.update(('android.permission.POST_NOTIFICATIONS', 'android.permission.RECEIVE_BOOT_COMPLETED'))
    expected.update(('android.permission.ACCESS_FINE_LOCATION', 'android.permission.ACCESS_COARSE_LOCATION'))
    # M5 (09)
    expected.update(('android.permission.ACCESS_NETWORK_STATE',))
    if (len(requests) != len(expected)
            or any(n.tag != 'uses-permission' or set(n.attrib) != {a + 'name'} for n in requests)
            or {n.get(a + 'name') for n in requests} != expected):
        raise SystemExit(f"{variant}: unexpected permission requests")
    features = root.findall('uses-feature')
    # M7 (11)
    location_features = {'android.hardware.location' + suffix for suffix in ('', '.gps', '.network')}
    if not location_features.issubset({n.get(a + 'name') for n in features}):
        raise SystemExit(f"{variant}: missing optional location hardware declaration")
    if (not any(n.get(a + 'name') == 'android.hardware.camera' for n in features)
            or any(n.get(a + 'required') != 'false' for n in features)):
        raise SystemExit(f"{variant}: camera and other hardware features must be optional")
    app = root.find('application')
    if app is None:
        raise SystemExit(f"{variant}: missing application element")
    if not app.get(a + 'localeConfig'):
        raise SystemExit(f"{variant}: missing localeConfig for per-app language selection")
    if app.get(a + 'allowBackup') != 'false':
        raise SystemExit(f"{variant}: allowBackup must be false")
    if app.get(a + 'usesCleartextTraffic') != 'false':
        raise SystemExit(f"{variant}: usesCleartextTraffic must be false")
    check_components(app, app_id, variant)
