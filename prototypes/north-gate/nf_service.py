"""North Gate: two authenticated private peers share one NearFuture station.
Run with Python 3.12+ -I -B. The operator owns the whole disposable host directory.
"""
import contextlib
import hashlib
import hmac
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import socket
import sqlite3
import stat
import sys
import time

STATION_SHA = 'f9a08b79ec93fe818006a0323e73fb637606e26498f8aa03100dc35c2a1253ba'
LOTS = {'alpha': 3, 'bravo': 5}
ACTIONS = {'join', 'deliver', 'recover', 'deliver-drop'}
HOST = '127.0.0.1'
DIGEST = lambda b: hashlib.sha256(b).hexdigest()


class Refusal(Exception):
    pass


def require(condition):
    if not condition:
        raise Refusal()


def regular(path, private=False):
    entry = path.lstat()
    require(stat.S_ISREG(entry.st_mode) and entry.st_nlink == 1 and
            not (getattr(entry, 'st_file_attributes', 0) & 0x400))
    if private and os.name == 'posix':
        require(entry.st_uid == os.geteuid() and entry.st_mode & 0o077 == 0)


def station_module():
    path = Path(__file__).resolve().with_name('station.py')
    regular(path)
    require(DIGEST(path.read_bytes()) == STATION_SHA and
            not (path.parent / '__pycache__').exists())
    spec = importlib.util.spec_from_file_location('north_gate_station', path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def root_ok(root):
    require(root.is_absolute() and root.resolve() == root and root.parent != root)
    station.check_directory(root)
    if os.name == 'posix':
        s = root.stat()
        require(s.st_uid == os.geteuid() and s.st_mode & 0o077 == 0)


def keyfile(path):
    regular(path, True)
    require(path.stat().st_size <= 160)
    text = path.read_bytes()
    m = re.fullmatch(rb'nf29:([0-9a-f]{32}):(alpha|bravo):([0-9a-f]{64})\n', text)
    require(m is not None)
    return m[1].decode(), m[2].decode(), bytes.fromhex(m[3].decode())


def init(root):
    require(root.is_absolute() and root.parent != root and root.resolve() == root)
    station.check_directory(root.parent)
    root.mkdir(mode=0o700)
    root_ok(root)
    match = secrets.token_hex(16)
    (root/'listener.lock').write_bytes(b'L')
    with contextlib.closing(sqlite3.connect(root/'state.sqlite', isolation_level=None)) as db:
        db.execute('pragma synchronous=FULL')
        station.start(db)
        station.close_north_gate(db)
        with station.transaction(db):
            db.execute('CREATE TABLE control (id INTEGER PRIMARY KEY CHECK(id=1), match TEXT, revoked INTEGER, running TEXT) STRICT')
            db.execute('INSERT INTO control VALUES(1,?,0,NULL)', (match,))
            db.execute('CREATE TABLE players (peer TEXT PRIMARY KEY, key_hash TEXT UNIQUE, delivered INTEGER CHECK(delivered IN (0,1))) STRICT')
            for peer in LOTS:
                secret = secrets.token_bytes(32)
                with (root/(peer+'.key')).open('xb') as f:
                    f.write(f'nf29:{match}:{peer}:{secret.hex()}\n'.encode())
                db.execute('INSERT INTO players VALUES(?,?,0)', (peer,DIGEST(secret)))
    emit({'ok':True,'match':match,'revision':42})


def connection(root):
    root_ok(root)
    path = root/'state.sqlite'
    regular(path, True)
    db = sqlite3.connect(path.as_uri()+'?mode=rw',uri=True,timeout=3,isolation_level=None)
    db.execute('pragma synchronous=FULL')
    return db


@contextlib.contextmanager
def exclusive(root):
    path = root/'listener.lock'
    regular(path, True)
    with path.open('r+b') as f:
        if os.name == 'nt':
            import msvcrt
            msvcrt.locking(f.fileno(),msvcrt.LK_NBLCK,1)
        else:
            import fcntl
            fcntl.flock(f,fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def control(db):
    row = db.execute('SELECT match,revoked,running FROM control WHERE id=1').fetchone()
    require(row is not None)
    return row


def active(db, run):
    _,revoked,running = control(db)
    return revoked == 0 and running == run


def shutdown(root, permanent):
    with contextlib.closing(connection(root)) as db:
        with station.transaction(db):
            db.execute('UPDATE control SET running=NULL, revoked=max(revoked,?) WHERE id=1',(int(permanent),))
        end = time.monotonic()+7
        while True:
            try:
                with exclusive(root):
                    _,revoked,running = control(db)
                    require(running is None and (not permanent or revoked))
                    emit({'ok':True,'stopped':True,'revoked':bool(revoked)})
                    return
            except OSError:
                require(time.monotonic()<end)
                time.sleep(.05)


def snapshot(db, match):
    players = dict(db.execute('SELECT peer,delivered FROM players ORDER BY peer'))
    require(set(players)==set(LOTS))
    qty = sum(LOTS[p]*v for p,v in players.items())
    rev, report, receipt = station.current_state(db)
    require(rev in (42,43))
    if rev == 42 and qty == 8:
        # Resume the same aggregate if the process died between durable steps.
        aggregate = dict(station.EXPECTED_REPORT, quantity=qty)
        station.accept(db,station.parse_report(station.wire(aggregate)))
        rev,report,receipt = station.current_state(db)
    require((rev==42 and qty<8 and report is None and receipt is None) or
            (rev==43 and qty==8 and report==station.wire(station.EXPECTED_REPORT)
             and receipt==station.make_receipt()))
    proof = None
    if receipt:
        proof = DIGEST(b'near-future/settlement/1\0'+match.encode()+b'\0alpha:3,bravo:5\0'+receipt)
    return dict(ok=True,match=match,revision=rev,delivered=qty,
                bulletin=json.loads(station.bulletin(rev)),
                receipt=json.loads(receipt) if receipt else None,
                receipt_sha256=DIGEST(receipt) if receipt else None,settlement_sha256=proof)


def mac(secret,*chunks):
    return hmac.digest(secret,b'nf-gate-v1\0'+b'\0'.join(chunks),'sha256').hex()


def line(sock,limit):
    buf=bytearray()
    end=time.monotonic()+2.5
    while len(buf)<limit:
        wait=end-time.monotonic()
        require(wait>0)
        sock.settimeout(wait)
        data=sock.recv(limit-len(buf))
        if not data:
            if not buf:
                raise EOFError()
            raise Refusal()
        buf.extend(data)
        if b'\n' in buf:
            require(buf.index(10)==len(buf)-1)
            return bytes(buf[:-1])
    raise Refusal()


def handle(sock,db,run,match,keys,end):
    nonce=secrets.token_hex(32).encode()
    sock.settimeout(2)
    sock.sendall(nonce+b'\n')
    raw=line(sock,256)
    parts=raw.split(b' ')
    require(len(parts)==4)
    who,verb,client,tag=parts
    peer,action=who.decode('ascii'),verb.decode('ascii')
    require(peer in LOTS and action in ACTIONS and re.fullmatch(rb'[a-f0-9]{64}',client))
    secret=keys[peer]
    expected=mac(secret,b'call',match.encode(),nonce,who,verb,client)
    require(hmac.compare_digest(tag,expected.encode()))
    is_drop=False
    with station.transaction(db):
        require(active(db,run) and time.monotonic()<end)
        if action in ('deliver','deliver-drop'):
            added=db.execute('UPDATE players SET delivered=1 WHERE peer=? AND delivered=0',(peer,)).rowcount
            is_drop=bool(added and action=='deliver-drop')
    result=snapshot(db,match)
    result['peer']=peer
    if is_drop:
        print('WITHHELD',peer,result['revision'],result['settlement_sha256'],flush=True)
        return
    body=station.wire(result).rstrip(b'\n')
    signature=mac(secret,b'reply',nonce,raw,body).encode()
    with station.transaction(db):
        require(active(db,run) and time.monotonic()<end)
        sock.settimeout(1)
        sock.sendall(signature+b' '+body+b'\n')


def serve(root,port,seconds):
    require((port==0 or 1024<=port<=65535) and 1<=seconds<=900)
    root_ok(root)
    run=secrets.token_hex(16)
    end=time.monotonic()+seconds
    with exclusive(root),contextlib.closing(connection(root)) as db,socket.socket() as listener:
        keys={}
        with station.transaction(db):
            match,revoked,_=control(db)
            require(not revoked)
            for peer in LOTS:
                m,p,key=keyfile(root/(peer+'.key'))
                require((m,p)==(match,peer))
                require(db.execute('SELECT key_hash FROM players WHERE peer=?',(peer,)).fetchone()==(DIGEST(key),))
                keys[peer]=key
            db.execute('UPDATE control SET running=? WHERE id=1',(run,))
        snapshot(db,match)
        if os.name=='nt':listener.setsockopt(socket.SOL_SOCKET,socket.SO_EXCLUSIVEADDRUSE,1)
        listener.bind((HOST,port))
        listener.listen(8)
        listener.settimeout(.15)
        require(active(db,run))
        print('READY',listener.getsockname()[1],flush=True)
        while time.monotonic()<end and active(db,run):
            try: sock,_=listener.accept()
            except socket.timeout:continue
            with sock:
                try:handle(sock,db,run,match,keys,end)
                except (Refusal,EOFError,OSError,UnicodeError):pass
    print('STOPPED',flush=True)


def client(path,port,action):
    require(action in ACTIONS and 1024<=port<=65535)
    match,peer,key=keyfile(path)
    with socket.create_connection((HOST,port),timeout=3) as sock:
        nonce=line(sock,80)
        require(re.fullmatch(rb'[a-f0-9]{64}',nonce))
        parts=[peer.encode(),action.encode(),secrets.token_hex(32).encode()]
        raw=b' '.join(parts+[mac(key,b'call',match.encode(),nonce,*parts).encode()])
        sock.sendall(raw+b'\n')
        try: answer=line(sock,2048)
        except EOFError:
            if action=='deliver-drop':
                emit({'ok':False,'status':'unknown'})
                return 75
            raise
        tag,_,body=answer.partition(b' ')
        require(hmac.compare_digest(tag,mac(key,b'reply',nonce,raw,body).encode()))
        obj=json.loads(body)
        require(obj['peer']==peer and obj['match']==match and obj['ok'] is True)
        emit(obj)
    return 0


def emit(value):
    print(json.dumps(value,separators=(',',':')),flush=True)


def main(args):
    global station
    require(sys.flags.isolated and sys.flags.dont_write_bytecode)
    os.umask(0o077)
    station=station_module()
    match args:
        case ['init',root]:init(Path(root))
        case ['serve',root,port,seconds]:serve(Path(root),int(port),int(seconds))
        case ['client',key,port,action]:return client(Path(key),int(port),action)
        case ['stop',root]:shutdown(Path(root),False)
        case ['revoke',root]:shutdown(Path(root),True)
        case _:raise Refusal()
    return 0


if __name__=='__main__':
    try: sys.exit(main(sys.argv[1:]))
    except (Refusal,EOFError,ValueError,OSError,sqlite3.Error,ImportError):
        emit({'ok':False,'status':'denied_or_unavailable'})
        sys.exit(1)

