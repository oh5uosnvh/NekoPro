#!/usr/bin/env python3
"""Exercise the actual 13->14 SQL against a synthetic SQLite v13 database; no user data."""
from pathlib import Path
import json, re, sqlite3, xml.etree.ElementTree as ET
root=Path(__file__).resolve().parents[1]
app=root/'NekoBox/app'
schema=app/'schemas/io.nekohasekai.sagernet.database.SagerDatabase'
v13=json.loads((schema/'13.json').read_text())['database']
v14=json.loads((schema/'14.json').read_text())['database']
db=sqlite3.connect(':memory:')
for e in v13['entities']: db.execute(e['createSql'].replace('${TABLE_NAME}',e['tableName']))
# Populate every old column so any destructive rewrite of profiles/groups/rules is detected.
for entity in v13['entities']:
    values=[]
    for field in entity['fields']:
        if field['columnName']=='id': value=7
        elif field['affinity']=='INTEGER': value=1
        elif field['affinity']=='BLOB': value=b'fixture-private-group-v3-opaque'
        else: value='fixture-'+field['columnName']
        values.append(value)
    cols=','.join('`'+f['columnName']+'`' for f in entity['fields'])
    db.execute('INSERT INTO '+entity['tableName']+' ('+cols+') VALUES ('+','.join('?' for _ in values)+')',values)
old={e['tableName']:db.execute('SELECT * FROM '+e['tableName']).fetchall() for e in v13['entities']}
source=(app/'src/main/java/io/nekohasekai/sagernet/database/SagerDatabase.kt').read_text()
block=source.split('val MIGRATION_13_14')[1].split('val MIGRATION_14_15')[0]
commands=re.findall(r'database.execSQL\("([^"\n]+)"\)',block)
assert len(commands)==6
for command in commands: db.execute(command)
for e in v13['entities']:
    cols=','.join('`'+f['columnName']+'`' for f in e['fields'])
    assert db.execute('SELECT '+cols+' FROM '+e['tableName']).fetchall()==old[e['tableName']]
assert db.execute('SELECT builtinKey,sourceUrl,subscriptionState,lastUpdateError,cachedRuleCount,skippedRuleCount FROM rules').fetchone()==('','','','',0,0)
rule_source=(app/'src/main/java/io/nekohasekai/sagernet/database/RuleEntity.kt').read_text()
queries={method:sql for sql,method in re.findall(r'@Query\("([^"\n]+)"\)\s+fun (updateRemote\w+)',rule_source)}
db.execute("UPDATE rules SET builtinKey='remote_google', sourceUrl='https://rules.example/new.yaml' WHERE id=7")
params=dict(id=7, key='remote_google', sourceUrl='https://rules.example/old.yaml',
            domains='full:rules.example', ips='', count=1, skipped=0, diagnostic='fixture')
before=db.execute('SELECT * FROM rules WHERE id=7').fetchone()
for query in queries.values(): assert db.execute(query, params).rowcount==0
assert db.execute('SELECT * FROM rules WHERE id=7').fetchone()==before
params['sourceUrl']='https://rules.example/new.yaml'
assert db.execute(queries['updateRemoteCache'], params).rowcount==1
assert db.execute('SELECT domains, subscriptionState, cachedRuleCount, userOrder FROM rules').fetchone()==('full:rules.example','ready',1,1)
for e in v14['entities']:
    actual={row[1]:(row[2],bool(row[3]),row[4]) for row in db.execute('PRAGMA table_info('+e['tableName']+')')}
    expected={f['columnName']:(f['affinity'],f['notNull'],f.get('defaultValue')) for f in e['fields']}
    assert actual==expected,(e['tableName'],actual,expected)
for lang in ['values','values-zh-rCN']:
    seen={}
    for file in (app/'src/main/res'/lang).glob('*.xml'):
        for elem in ET.parse(file).getroot():
            name=elem.get('name')
            if name and name.startswith('route_'):
                key=(elem.tag,name)
                assert key not in seen, (key,seen.get(key),file)
                seen[key]=file
menu=ET.parse(app/'src/main/res/menu/route_unified.xml').getroot()
assert len(list(menu))==1
android='{http://schemas.android.com/apk/res/android}'
attrs='{http://schemas.android.com/apk/res-auto}'
assert menu[0].get(android+'icon')=='@drawable/ic_route_menu_add'
res=app/'src/main/res'
preferences=ET.parse(res/'xml/route_preferences.xml').getroot()
keys=[node.get(attrs+'key') for node in preferences]
assert keys[keys.index('serverConfig') + 1]=='routeRuleUrl'
assert 'routeRemoteSource' not in keys and 'routeRemoteUpdate' not in keys
warning=ET.parse(res/'layout/layout_empty_route.xml').getroot()
assert warning.get(attrs+'cardCornerRadius')=='@dimen/ui_unified_card_radius'
assert warning.find('.//TextView').get(android+'textStyle')=='normal'
backup={node.get(android+'id'):node for node in ET.parse(res/'layout/backup_unified.xml').iter()
        if node.get(android+'id')}
for key in ['webdav_settings', 'backup_to_webdav', 'restore_from_webdav']:
    button=backup['@+id/'+key]
    for attr in ['style', android+'layout_height', attrs+'cornerRadius', attrs+'backgroundTint']:
        assert button.get(attr)==backup['@+id/action_import_file'].get(attr), (key, attr)
print('PASS: URL field position, removed footer, route warning/menu, WebDAV button style')
fragment=(app/'src/main/java/io/nekohasekai/sagernet/ui/RouteFragment.kt').read_text()
assert 'GroupDragScroll.pixels(recyclerView, viewSizeOutOfBounds)' in fragment
assert 'R.menu.route_unified' in fragment and 'rulesDao.reset()' not in fragment
assert 'ChoiceMenuPopup' not in fragment
assert 'FlMenu.show' in (app/'src/main/java/io/nekohasekai/sagernet/ui/RouteOutboundMenu.kt').read_text()
group_codec=(app/'src/main/java/io/nekohasekai/sagernet/database/ProxyGroup.kt').read_text()
assert 'output.writeInt(4)' in group_codec and 'if (version >= 3)' in group_codec
print('PASS: actual migration SQL preserves all v13 fields and opaque blobs, matches v14 schema')
print('PASS: new metadata defaults; route resource uniqueness; single toolbar action; FlMenu/drag API; group v3 compatibility')
