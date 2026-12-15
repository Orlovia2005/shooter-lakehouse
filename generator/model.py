"""Deterministic synthetic shooter telemetry. Times are naive UTC (Iceberg timestamp)."""
from datetime import date
from decimal import Decimal
import numpy as np

PLATFORMS = np.array(['pc', 'ps', 'xbox', 'mobile'])
COUNTRIES = np.array(['RU', 'US', 'DE', 'BR', 'TR', 'PL', 'KZ', 'FR', 'GB', 'IN'])
MODES = np.array(['ranked', 'casual', 'deathmatch'])
MAPS = np.array(['harbor', 'station', 'outpost', 'metro', 'factory'])
REGIONS = np.array(['eu', 'na', 'asia'])
EVENTS = np.array(['player_move', 'aim_update', 'shot_fired', 'damage_taken', 'match_tick', 'network_sample', 'shop_open', 'tutorial_step'])
EVENT_WEIGHTS = [.31, .24, .15, .10, .12, .06, .01, .01]
PRODUCTS = np.array(['coins_small', 'coins_medium', 'battle_pass', 'skin_bundle', 'coins_large'])
PRICES = [Decimal('1.99'), Decimal('4.99'), Decimal('9.99'), Decimal('14.99'), Decimal('29.99')]
US = 1_000_000
DAY = 86400 * US

def rng_for(seed, *parts):
    return np.random.default_rng(np.random.SeedSequence([seed, *parts]))

def time_array(micros):
    return np.asarray(micros, dtype=np.int64).astype('datetime64[us]')

def make_users(seed, n, days, start):
    r = rng_for(seed, 1)
    base = int(np.datetime64(start, 'us').astype('int64'))
    reg_day = r.integers(0, days, n)
    reg_sec = r.integers(0, 3600 * 10, n)  # before first possible session
    platform = r.choice(PLATFORMS, n, p=[.43,.19,.14,.24])
    source = r.choice(['organic','ads','referral'], n, p=[.48,.40,.12])
    campaign = [None if x=='organic' else f'{x}_{int(y):02}' for x,y in zip(source,r.integers(1,21,n))]
    bot = r.random(n)<.015
    test = r.random(n)<.008
    propensity = r.uniform(.45, 1.5, n)
    records = dict(user_id=np.arange(1,n+1,dtype=np.int64), registered_at=time_array(base+reg_day*DAY+reg_sec*US), platform=platform, country=r.choice(COUNTRIES,n), install_source=source, campaign_id=campaign, is_bot=bot, is_test=test)
    return records, dict(base=base, reg_day=reg_day, platform=platform, propensity=propensity, bot=bot, test=test)

def sessions_for(seed, day, days, users):
    r = rng_for(seed, 2, day)
    age = day-users['reg_day']
    p = np.where(age==0,.83, .055+.38*np.exp(-np.maximum(age,0)/7)+.13*np.exp(-np.maximum(age,0)/55))
    active = np.flatnonzero((age>=0)&(r.random(len(age))<np.minimum(.98,p*users['propensity'])))
    repeat = active[r.random(len(active))<.31]
    # First session starts 10–16 UTC, second 17–23 UTC, so there is no overlap.
    who = np.concatenate([active,repeat]); n=len(who)
    hour = np.concatenate([r.integers(10,17,len(active)),r.integers(17,24,len(repeat))])
    length = r.integers(22*60,55*60,n)
    t0 = users['base']+day*DAY+hour*3600*US
    ids = np.array([f's{day:03}-{i:07}' for i in range(n)], dtype=str)
    version = np.full(n, f'1.{day//21}.0')
    opened = (hour==23)&(r.random(n)<.05)&(day==days-1)
    end = time_array(t0+length*US); end[opened]=np.datetime64('NaT','us')
    return dict(session_id=ids,user_id=who.astype(np.int64)+1,started_at=time_array(t0),ended_at=end,platform=users['platform'][who],app_version=version), dict(t0=t0,length=length,hour=hour,who=who,ids=ids,platform=users['platform'][who],version=version)

def matches_for(seed, day, s):
    r=rng_for(seed,3,day)
    m={k:[] for k in ['match_id','mode','map','region','started_at','ended_at']}
    p={k:[] for k in ['match_id','user_id','match_started_at','mode','kills','deaths','assists','damage','is_win','queue_time_sec','left_early','skill_rating']}
    for hour in range(10,24):
        idx=np.flatnonzero(s['hour']==hour); r.shuffle(idx)
        for a in range(0,len(idx)-9,10):
            group=idx[a:a+10]; mid=f'm{day:03}-{len(m["match_id"]):07}'
            mode=str(r.choice(MODES)); t=int(s['t0'][group[0]])+120*US
            end=t+int(r.integers(8*60,16*60))*US
            for key,value in zip(m,(mid,mode,str(r.choice(MAPS)),str(r.choice(REGIONS)),np.datetime64(t,'us'),np.datetime64(end,'us'))): m[key].append(value)
            # Every kill by one team corresponds to a death by the opposing team.
            kills=r.poisson(10,10); deaths=np.concatenate([r.multinomial(int(sum(kills[5:])),[.2]*5),r.multinomial(int(sum(kills[:5])),[.2]*5)])
            winner = int(sum(kills[5:])>sum(kills[:5])) if sum(kills[5:])!=sum(kills[:5]) else int(r.integers(0,2))
            for j,k in enumerate(group):
                values=(mid,int(s['who'][k])+1,np.datetime64(t,'us'),mode,int(kills[j]),int(deaths[j]),int(r.poisson(4)),int(kills[j]*100+r.integers(0,400)),j//5==winner,int(r.integers(5,115)),bool(r.random()<.04),int(r.integers(800,2500)))
                for key,value in zip(p,values): p[key].append(value)
    return m,p

def payments_for(seed,day,days,s,users):
    r=rng_for(seed,4,day); n=len(s['who'])
    chosen=np.flatnonzero((r.random(n)<.018)&~users['bot'][s['who']]&~users['test'][s['who']])
    result={k:[] for k in ['payment_id','user_id','paid_at','amount_usd','product_id','is_refunded','refunded_at']}
    for j,k in enumerate(chosen):
        t=int(s['t0'][k])+int(r.integers(60,int(s['length'][k])))*US
        prod=int(r.choice(5,p=[.40,.25,.19,.11,.05])); refund=t+int(r.integers(1,8))*DAY
        is_refund=bool(r.random()<.055 and refund<users['base']+days*DAY)
        vals=(f'p{day:03}-{j:07}',int(s['who'][k])+1,np.datetime64(t,'us'),PRICES[prod],str(PRODUCTS[prod]),is_refund,np.datetime64(refund,'us') if is_refund else None)
        for key,value in zip(result,vals): result[key].append(value)
    return result

def events_for(seed, day, batch, n, s):
    """Columnar output. Props values are telemetry, not filler/padding."""
    r=rng_for(seed,5,day,batch); idx=r.integers(0,len(s['who']),n)
    offsets=(r.random(n)*s['length'][idx]*US).astype(np.int64)
    names=r.choice(EVENTS,n,p=EVENT_WEIGHTS)
    t=s['t0'][idx]+offsets
    trace=[b.tobytes().hex() for b in np.frombuffer(r.bytes(n*16),dtype='V16')]
    # Per-event measurements imitate client/server telemetry, including common tracing metadata.
    x=r.integers(-15000,15001,n); y=r.integers(-15000,15001,n)
    detail=[f'{a/100:.2f},{b/100:.2f}' for a,b in zip(x,y)]
    props=np.empty((n,7),dtype=object)
    props[:,0]=trace
    props[:,1]=(offsets//16667).astype(str)
    props[:,2]=r.integers(8,220,n).astype(str)
    props[:,3]=r.integers(30,241,n).astype(str)
    props[:,4]=detail
    props[:,5]=r.integers(1,1025,n).astype(str)
    props[:,6]=np.where(names=='tutorial_step',r.integers(1,8,n).astype(str),np.where(names=='shop_open','store',''))
    return dict(event_id=[f'e{day:03}-{batch:06}-{i:07}' for i in range(n)],event_ts=time_array(t),user_id=s['who'][idx].astype(np.int64)+1,session_id=s['ids'][idx],event_name=names,app_version=s['version'][idx],platform=s['platform'][idx]), props
