import unittest
import numpy as np
from generator import model as m

class GeneratorTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.users, cls.u = m.make_users(42, 5000, 90, '2026-08-01')
        cls.day=41
        cls.sessions,cls.s=m.sessions_for(42,cls.day,90,cls.u)
        cls.matches,cls.players=m.matches_for(42,cls.day,cls.s)
        cls.payments=m.payments_for(42,cls.day,90,cls.s,cls.u)
        cls.events,cls.props=m.events_for(42,cls.day,0,20000,cls.s)

    def test_users(self):
        u=self.users
        self.assertEqual(len(set(u['user_id'])),5000)
        self.assertTrue(all((src=='organic')==(cam is None) for src,cam in zip(u['install_source'],u['campaign_id'])))
        self.assertTrue(any(u['is_bot']) and any(u['is_test']))

    def test_sessions(self):
        s=self.sessions; who=s['user_id']-1
        self.assertEqual(len(set(s['session_id'])),len(who))
        self.assertTrue(np.all(s['started_at']>=self.users['registered_at'][who]))
        self.assertTrue(np.all(s['ended_at']>s['started_at']))
        self.assertTrue(np.all(s['platform']==self.users['platform'][who]))
        for uid in set(who):
            idx=np.flatnonzero(who==uid); self.assertLessEqual(len(idx),2)
            if len(idx)==2: self.assertLess(s['ended_at'][idx[0]],s['started_at'][idx[1]])

    def test_events(self):
        lookup={sid:i for i,sid in enumerate(self.sessions['session_id'])}
        e=self.events; self.assertEqual(len(set(e['event_id'])),20000)
        idx=np.array([lookup[sid] for sid in e['session_id']])
        self.assertTrue(np.all(e['user_id']==self.sessions['user_id'][idx]))
        self.assertTrue(np.all(e['event_ts']>=self.sessions['started_at'][idx]))
        self.assertTrue(np.all(e['event_ts']<self.sessions['ended_at'][idx]))
        self.assertEqual(self.props.shape,(20000,7))
        self.assertTrue(all(len(v)==32 for v in self.props[:,0]))

    def test_matches(self):
        matches=self.matches; p=self.players
        self.assertEqual(len(set(zip(p['match_id'],p['user_id']))),len(p['user_id']))
        self.assertEqual(len(set(matches['match_id'])),len(matches['match_id']))
        self.assertEqual(len(p['match_id']),10*len(matches['match_id']))
        self.assertEqual(sum(p['kills']),sum(p['deaths']))
        lookup={(int(uid),t):end for uid,t,end in zip(self.sessions['user_id'],self.sessions['started_at'],self.sessions['ended_at'])}
        match_ends=dict(zip(matches['match_id'],matches['ended_at']))
        for uid,mid,t in zip(p['user_id'],p['match_id'],p['match_started_at']):
            self.assertLessEqual(match_ends[mid],lookup[(uid,t-np.timedelta64(120,'s'))])
        self.assertEqual(sum(p['is_win']),5*len(matches['match_id']))

    def test_payments(self):
        p=self.payments
        self.assertTrue(all(x>0 for x in p['amount_usd']))
        for uid,t,refunded,refund in zip(p['user_id'],p['paid_at'],p['is_refunded'],p['refunded_at']):
            self.assertFalse(self.u['bot'][uid-1] or self.u['test'][uid-1])
            self.assertEqual(refunded,refund is not None)
            if refunded: self.assertGreater(refund,t)
            idx=np.flatnonzero(self.sessions['user_id']==uid)
            self.assertTrue(any(self.sessions['started_at'][i]<=t<self.sessions['ended_at'][i] for i in idx))

    def test_reproducible(self):
        e,props=m.events_for(42,self.day,0,20000,self.s)
        self.assertTrue(np.array_equal(e['event_ts'],self.events['event_ts']))
        self.assertTrue(np.array_equal(props,self.props))
        next_e,_=m.events_for(42,self.day,1,1000,self.s)
        self.assertFalse(set(next_e['event_id'])&set(e['event_id']))

    def test_open_sessions(self):
        s,_=m.sessions_for(42,89,90,self.u)
        self.assertTrue(np.any(np.isnat(s['ended_at'])))
        s,_=m.sessions_for(42,88,90,self.u)
        self.assertFalse(np.any(np.isnat(s['ended_at'])))

if __name__=='__main__': unittest.main()
