# Flatten a Telegram Desktop result.json export into one line per message: id|date|sender|>reply_to|text {reactions}
# Usage: python3 -I flatten.py <result.json> > chat.txt  (edit the `ab` map for the senders of the export)
import json,sys
d=json.load(open(sys.argv[1]))
def txt(t):
    if isinstance(t,str): return t
    if isinstance(t,dict): return txt(t.get('text',''))
    if isinstance(t,list): return ''.join(txt(x) for x in t)
    return ''
def body(m):
    s=txt(m.get('text',''))
    rm=m.get('rich_message')
    if not s and rm:
        s=' / '.join(txt(b.get('text','')) for b in rm.get('blocks',[]))
    if m.get('media_type'): s=f"[{m['media_type']}] "+s
    elif m.get('photo'): s="[photo] "+s
    return s.replace('\n',' ⏎ ')
ab={'Pino Scotto':'PINO','Richard Philip Henry John Benson':'RICH','Donatello Pinto':'CALA','Youtubo Anche Io':'YTB','Alessandro Barbero':'BARB','Vittorio Sgarbi':'SGAR','Germano Mosconi':'MOSC','Xah Lee':'XAH','Alessandro Orlando':'ORL','ᛗartina Fuda':'MART','Silvio Berger':'SILV','Benkio':'BENK'}
for m in d['messages']:
    if m['type']!='message': continue
    r=''.join(f"{x['emoji'] if 'emoji' in x else '?'}{x['count']}" for x in m.get('reactions',[]))
    rep=m.get('reply_to_message_id','')
    print(f"{m['id']}|{m['date'][5:16]}|{ab.get(m.get('from'),m.get('from'))}|{'>'+str(rep) if rep else ''}|{body(m)}{' {'+r+'}' if r else ''}")
