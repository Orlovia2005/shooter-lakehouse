"""CLI: init, generate (default 10 decimal GB), demo, status, reset, test."""
import argparse
import hashlib
import json
import math
import os
import time
from datetime import date
from pathlib import Path

import numpy as np
import pyarrow as pa
import trino
from pyiceberg.catalog import load_catalog
from . import model

SOURCE = ['dim_users','fact_sessions','fact_events','fact_matches','fact_match_players','fact_payments']
ALL = SOURCE + ['agg_user_daily','agg_metrics_daily']
SQL_PATH=Path(__file__).resolve().parents[1]/'sql'/'01_create_tables.sql'

def connection():
    return trino.dbapi.connect(host=os.getenv('TRINO_HOST','localhost'),port=int(os.getenv('TRINO_PORT','8080')),user='lakehouse',http_scheme='http',request_timeout=120)

def wait_trino():
    for i in range(60):
        try:
            c=connection(); q=c.cursor(); q.execute('SHOW SCHEMAS FROM lake'); q.fetchall(); return c
        except Exception as ex:
            if i==59: raise RuntimeError('Trino or REST catalog unavailable') from ex
            time.sleep(3)

def execute(c, sql):
    q=c.cursor(); q.execute(sql); return q.fetchall()

def init():
    c=wait_trino()
    for statement in SQL_PATH.read_text(encoding='utf-8').split(';'):
        if statement.strip(): execute(c,statement)
    c.close(); print('Created/verified 8 Iceberg tables.',flush=True)

def catalog():
    return load_catalog('lake', **{'type':'rest','uri':os.getenv('ICEBERG_URI','http://localhost:8181'), 's3.endpoint':os.getenv('S3_ENDPOINT','http://localhost:9000'), 's3.access-key-id':os.getenv('MINIO_USER','lakeadmin'), 's3.secret-access-key':os.getenv('MINIO_PASSWORD','lakepassword'), 's3.region':'us-east-1', 's3.force-virtual-addressing':'false', 'py-io-impl':'pyiceberg.io.pyarrow.PyArrowFileIO'})

def summary(snapshot):
    return snapshot.summary.additional_properties if snapshot and snapshot.summary else {}

def file_bytes(table):
    snap=table.current_snapshot()
    if not snap: return 0
    s=summary(snap)
    if 'total-files-size' in s: return int(s['total-files-size'])
    return sum(f.file.file_size_in_bytes for f in table.scan().plan_files())

def records(table):
    snap=table.current_snapshot()
    if not snap: return 0
    s=summary(snap)
    if 'total-records' in s: return int(s['total-records'])
    return sum(f.file.record_count for f in table.scan().plan_files())

class Writer:
    def __init__(self, table, run):
        self.table=table; self.run=run; self.batches={}
        for snap in table.metadata.snapshots:
            s=summary(snap)
            if s.get('generator.run')!=run or not s.get('generator.batch'):
                # Trino CREATE TABLE can commit an initial empty snapshot.
                # Ignore only untagged, file-free snapshots preceding our batches.
                if (not self.batches and not s.get('generator.run')
                        and not s.get('generator.batch')
                        and int(s.get('total-records', 0)) == 0
                        and not any(table.scan(snapshot_id=snap.snapshot_id).plan_files())):
                    continue
                raise RuntimeError(f'{table.name()} contains unrelated data/configuration. Use status or explicit reset.')
            self.batches[s['generator.batch']]=int(s.get('added-files-size',0))
    def append(self, tag, data, props=None):
        if tag in self.batches: return self.batches[tag]
        n=len(next(iter(data.values())))
        if n==0: return 0
        schema=self.table.schema().as_arrow()
        if props is not None:
            keys=['trace_id','client_tick','rtt_ms','fps','position_xy','server_slot','detail']
            offsets=pa.array(np.arange(0,(n+1)*len(keys),len(keys),dtype=np.int32))
            map_type=schema.field('props').type
            key_array=pa.array(np.tile(keys,n),type=map_type.key_type)
            vals=pa.array(props.reshape(-1),type=map_type.item_type)
            data={**data,'props':pa.MapArray.from_arrays(offsets,key_array,vals,type=map_type)}
        # Arrow explicitly follows table schema, including decimal and timestamp precision.
        arr={}
        for field in schema:
            val=data[field.name]
            if pa.types.is_timestamp(field.type):
                val=np.asarray(val,dtype='datetime64[us]')
                arr[field.name]=pa.array(val,type=field.type,mask=np.isnat(val))
            else: arr[field.name]=pa.array(val,type=field.type) if not isinstance(val,pa.Array) else val
        arrow=pa.Table.from_pydict(arr,schema=schema)
        before=file_bytes(self.table)
        self.table.append(arrow,snapshot_properties={'generator.run':self.run,'generator.batch':tag})
        self.table.refresh()
        added=int(summary(self.table.current_snapshot()).get('added-files-size',file_bytes(self.table)-before))
        self.batches[tag]=added
        return added

def status():
    c=wait_trino(); total=0
    print(f'{"table":25} {"rows":>15} {"Parquet bytes":>18}')
    for name in ALL:
        rows,sz=execute(c,f'SELECT coalesce(sum(record_count),0), coalesce(sum(file_size_in_bytes),0) FROM lake.shooter."{name}$files" WHERE content=0')[0]
        total+=int(sz); print(f'{name:25} {int(rows):15,} {int(sz):18,}')
    print(f'Total current data files: {total:,} bytes / {total/1e9:.3f} GB / {total/2**30:.3f} GiB')
    c.close()

def reset(yes):
    if not yes: raise SystemExit('Destructive operation: pass --yes to drop the eight project tables.')
    c=wait_trino()
    for name in reversed(ALL): execute(c,f'DROP TABLE IF EXISTS lake.shooter.{name}')
    c.close(); print('Project tables dropped. Run init/generate to recreate them. Old orphan objects may require cleanup.')

def generate(args):
    if not (args.target_gb>0 and 1<=args.days<=365 and args.users>=100 and 1000<=args.event_batch<=500000 and args.seed>=0):
        raise SystemExit('Invalid parameters: positive size, 1..365 days, >=100 users, batch 1000..500000, seed >=0.')
    start=date.fromisoformat(args.start_date).isoformat()
    config={'model':1,'target_gb':args.target_gb,'days':args.days,'users':args.users,'seed':args.seed,'start':start,'event_batch':args.event_batch}
    run=hashlib.sha256(json.dumps(config,sort_keys=True).encode()).hexdigest()[:20]
    init(); cat=catalog(); writers={n:Writer(cat.load_table(('shooter',n)),run) for n in SOURCE}
    if not args.resume and any(w.batches for w in writers.values()): raise SystemExit('Data already exists. Use the same command with --resume, or reset --yes to start over.')
    print('Config:',json.dumps(config), 'run:',run,flush=True)
    users, u=model.make_users(args.seed,args.users,args.days,start)
    writers['dim_users'].append('users',users)
    counts=[]
    for d in range(args.days):
        sessions,s=model.sessions_for(args.seed,d,args.days,u); counts.append(len(s['who']))
        tag=f'day-{d}'
        if tag not in writers['fact_sessions'].batches: writers['fact_sessions'].append(tag,sessions)
        if tag not in writers['fact_matches'].batches or tag not in writers['fact_match_players'].batches:
            m,p=model.matches_for(args.seed,d,s)
            writers['fact_matches'].append(tag,m); writers['fact_match_players'].append(tag,p)
        if tag not in writers['fact_payments'].batches: writers['fact_payments'].append(tag,model.payments_for(args.seed,d,args.days,s,u))
        print(f'Base {d+1}/{args.days}: {counts[-1]:,} sessions',flush=True)
    base=sum(file_bytes(w.table) for n,w in writers.items() if n!='fact_events')
    target=int(args.target_gb*1e9); event_target=target-base
    if event_target<=0: raise SystemExit(f'Base tables already occupy {base/1e9:.3f} GB. Choose a larger target or fewer users.')
    if sum(counts)==0: raise SystemExit('No sessions generated; cannot produce telemetry.')
    w=writers['fact_events']; bpr=95.0
    # Proportional quotas give busier days more events. Progress is measured from committed compressed Parquet files.
    for d,cnt in enumerate(counts):
        if not cnt: continue
        quota=event_target*cnt/sum(counts)
        _,s=model.sessions_for(args.seed,d,args.days,u)
        prefix=f'events-{d}-'; existing={int(k[len(prefix):]):v for k,v in w.batches.items() if k.startswith(prefix)}
        if sorted(existing)!=list(range(len(existing))): raise RuntimeError('Noncontiguous committed event batches; reset required.')
        day_bytes=sum(existing.values()); batch=len(existing)
        while day_bytes < quota:
            # At most one small batch overshoot per day; final status is authoritative.
            n=min(args.event_batch,max(1000,math.ceil((quota-day_bytes)/max(bpr,1))))
            data,props=model.events_for(args.seed,d,batch,n,s)
            added=w.append(f'{prefix}{batch}',data,props)
            if added<=0: raise RuntimeError('No data bytes committed.')
            day_bytes+=added; batch+=1; bpr=.25*bpr+.75*(added/n)
            print(f'Events day {d+1}/{args.days}, batch {batch}, +{n:,} rows, {((base+file_bytes(w.table))/1e9):.3f}/{args.target_gb:g} GB',flush=True)
        print(f'Events day {d+1}: {day_bytes/1e6:.1f} MB, {batch} batches',flush=True)
    status()

def bootstrap():
    """Prepare the full default dataset without resetting existing tables."""
    init()
    cat = catalog()
    source = {n: cat.load_table(('shooter', n)) for n in SOURCE}
    raw_counts = {n: records(t) for n, t in source.items()}
    raw_bytes = sum(file_bytes(t) for t in source.values())
    c = wait_trino()
    try:
        days, first_day, last_day = execute(c, """
            SELECT count(*), min(dt), max(dt)
            FROM lake.shooter.agg_metrics_daily
        """)[0]
    finally:
        c.close()
    # Preserve an already prepared full dataset (including compacted files).
    if (all(v > 0 for v in raw_counts.values())
            and raw_counts['dim_users'] == 100000
            and raw_bytes >= 9_900_000_000
            and days == 90
            and str(first_day) == '2026-08-01'
            and str(last_day) == '2026-10-29'
            and records(cat.load_table(('shooter', 'agg_user_daily'))) > 0):
        print('Existing full dataset found; reusing source tables.', flush=True)
        status()
        return
    # Same deterministic parameters as generate. On interrupted first boot,
    # committed batches are reused. Incompatible existing data is rejected
    # by Writer; no automatic reset or deletion is performed.
    generate(argparse.Namespace(
        target_gb=10.0, users=100000, days=90, start_date='2026-08-01',
        seed=42, event_batch=250000, resume=True
    ))

def main():
    p=argparse.ArgumentParser(description=__doc__); sub=p.add_subparsers(dest='cmd',required=True)
    sub.add_parser('init'); sub.add_parser('status'); sub.add_parser('test'); sub.add_parser('bootstrap')
    reset_p=sub.add_parser('reset'); reset_p.add_argument('--yes',action='store_true')
    for cmd in ['generate','demo']:
        q=sub.add_parser(cmd); small=cmd=='demo'
        q.add_argument('--target-gb',type=float,default=.025 if small else 10.0)
        q.add_argument('--users',type=int,default=1000 if small else 100000)
        q.add_argument('--days',type=int,default=14 if small else 90)
        q.add_argument('--start-date',default='2026-08-01'); q.add_argument('--seed',type=int,default=42)
        q.add_argument('--event-batch',type=int,default=250000); q.add_argument('--resume',action='store_true')
    args=p.parse_args()
    if args.cmd=='bootstrap': bootstrap()
    elif args.cmd=='init': init()
    elif args.cmd=='status': status()
    elif args.cmd=='reset': reset(args.yes)
    elif args.cmd=='test':
        import unittest
        suite=unittest.defaultTestLoader.discover('tests'); result=unittest.TextTestRunner(verbosity=2).run(suite); raise SystemExit(not result.wasSuccessful())
    else: generate(args)

if __name__=='__main__': main()
