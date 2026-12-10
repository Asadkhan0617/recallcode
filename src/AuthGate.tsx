import { useEffect, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { ArrowRight, Check, LockKeyhole, Mail, ShieldCheck, Sparkles } from 'lucide-react'
import { useQuery } from '@tanstack/react-query'
import { apiRequest, authRequest, refreshAccessToken, setAccessToken } from './lib/api'

type AuthResult = { accessToken: string; expiresIn: number }
type User = { id: string; name: string; email: string }

export default function AuthGate({ children }: { children: (user: User, signOut: () => Promise<void>) => ReactNode }) {
  const me = useQuery({ queryKey: ['me'], retry: false, queryFn: async () => {
    if (!await refreshAccessToken()) return null
    try { return await apiRequest<User>('/users/me') } catch (error) { if (error instanceof Error && /401|expired/i.test(error.message)) return null; throw error }
  } })
  const signOut = async () => { try { await authRequest('/logout') } finally { setAccessToken(null); await me.refetch() } }
  if (window.location.pathname === '/unsubscribe') return <Unsubscribe />
  if (me.isPending) return <div className="boot-screen"><div className="brand-mark"><span>r</span><i /></div><span>Connecting to your RecallCode workspace…</span></div>
  if (me.isError) return <div className="boot-screen"><div className="service-card"><div className="service-icon"><ShieldCheck size={21} /></div><h2>Couldn’t reach RecallCode</h2><p>Start the database and API, then reload this page.</p><code>docker compose up --build</code><button className="primary-button" onClick={() => void me.refetch()}>Try again <ArrowRight size={14} /></button></div></div>
  if (!me.data) return <AuthScreen onSuccess={() => void me.refetch()} />
  return <>{children(me.data, signOut)}</>
}

function Unsubscribe() {
  const token = new URLSearchParams(window.location.search).get('token')
  const [state, setState] = useState<'pending'|'done'|'error'>('pending')
  const [message, setMessage] = useState('Updating your reminder preferences…')
  useEffect(() => {
    if (!token) { setState('error'); setMessage('This unsubscribe link is invalid or expired.'); return }
    void fetch('/api/v1/notifications/unsubscribe', { method: 'POST', headers: {'Content-Type':'application/json'}, body: JSON.stringify({token}) })
      .then(async response => { if (!response.ok) throw new Error('This unsubscribe link is invalid or expired.'); setState('done'); setMessage('Email reminders have been turned off.') })
      .catch(error => { setState('error'); setMessage(error instanceof Error ? error.message : 'Could not update reminder preferences.') })
  }, [token])
  return <main className="auth-page"><div className="auth-brand"><div className="brand-mark"><span>r</span><i/></div><span>recall<span className="brand-light">code</span></span></div><section className="auth-card unsubscribe-card"><div className="auth-card-icon">{state==='done'?<Check size={16}/>:<ShieldCheck size={16}/>}</div><h2>Email reminders</h2><p>{message}</p><a className="secondary-button" href="/">Return to RecallCode <ArrowRight size={14}/></a></section></main>
}

function AuthScreen({ onSuccess }: { onSuccess: () => void }) {
  const [mode, setMode] = useState<'login'|'register'|'forgot'>('login')
  const [name, setName] = useState(''); const [email, setEmail] = useState(''); const [password, setPassword] = useState('')
  const [busy, setBusy] = useState(false); const [error, setError] = useState(''); const [notice, setNotice] = useState('')
  const resetToken = new URLSearchParams(window.location.search).get('token')
  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    const token = params.get('token')
    if (window.location.pathname === '/verify' && token) {
      void fetch('/api/v1/auth/verify-email',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({token})}).then(async r=>{if(!r.ok)throw new Error('This verification link is invalid or expired.');setNotice('Email verified. Sign in to continue.');history.replaceState({},'', '/')}).catch(e=>setError(e instanceof Error?e.message:'Could not verify email.'))
    } else if (window.location.pathname === '/reset-password' && token) { setMode('forgot'); setNotice('Choose a new password to finish resetting your account.'); }
  }, [])
  const submit = async (event: FormEvent) => {
    event.preventDefault(); setBusy(true); setError(''); setNotice('')
    try {
      if (mode === 'register') { const r=await authRequest<{message:string}>('/register',{name,email,password});setNotice(r.message+'. Check your email for a verification link.');setMode('login') }
      else if (mode === 'forgot') {
        if (resetToken) { await authRequest('/reset-password',{token:resetToken,password});setNotice('Password changed. Sign in with your new password.');history.replaceState({},'','/');setMode('login') }
        else { const r=await authRequest<{message:string}>('/forgot-password',{email});setNotice(r.message) }
      } else { const result=await authRequest<AuthResult>('/login',{email,password});setAccessToken(result.accessToken);onSuccess() }
    } catch(e) { setError(e instanceof Error?e.message:'Something went wrong. Try again.') } finally {setBusy(false)}
  }
  return <main className="auth-page"><div className="auth-brand"><div className="brand-mark"><span>r</span><i /></div><span>recall<span className="brand-light">code</span></span></div><div className="auth-layout"><section className="auth-story"><div className="auth-orb"><span>r</span><i /><b /><em /></div><span className="auth-kicker"><Sparkles size={13} /> PRACTICE THAT STICKS</span><h1>Remember the<br/>patterns <span className="serif-accent">behind it.</span></h1><p>Build a calmer, more consistent interview-prep habit. One thoughtful review at a time.</p><div className="auth-points"><span><Check size={14} /> A short daily review queue</span><span><Check size={14} /> Your notes and code stay private</span><span><Check size={14} /> Practice progress you can see</span></div></section><section className="auth-card"><div className="auth-card-heading"><div className="auth-card-icon"><LockKeyhole size={16} /></div><h2>{mode==='register'?'Create your account':mode==='forgot'?'Reset your password':'Welcome back'}</h2><p>{mode==='register'?'Start building stronger recall today.':mode==='forgot'?(resetToken?'Choose a new password for your account.':'We’ll send a password reset link if that email is registered.'):'Sign in to pick up where you left off.'}</p></div>{error&&<div className="auth-error" role="alert">{error}</div>}{notice&&<div className="auth-notice" role="status"><Check size={14}/>{notice}</div>}<form onSubmit={submit} className="auth-form">{mode==='register'&&<label className="field-label">Your name<input autoComplete="name" required minLength={1} maxLength={80} value={name} onChange={e=>setName(e.target.value)} placeholder="Asha Patel"/></label>}{(mode!=='forgot'||!resetToken)&&<label className="field-label">Email address<span className="auth-input"><Mail size={15}/><input autoComplete="email" required type="email" maxLength={254} value={email} onChange={e=>setEmail(e.target.value)} placeholder="you@example.com"/></span></label>}{mode!=='forgot'||resetToken?<label className="field-label">Password<span className="auth-input"><LockKeyhole size={14}/><input autoComplete={mode==='login'?'current-password':'new-password'} required type="password" minLength={10} maxLength={72} value={password} onChange={e=>setPassword(e.target.value)} placeholder="At least 10 characters"/></span></label>:null}{mode==='login'&&<button type="button" className="auth-forgot" onClick={()=>{setMode('forgot');setError('');setNotice('')}}>Forgot password?</button>}<button className="auth-submit" disabled={busy}>{busy?'Please wait…':mode==='register'?'Create account':mode==='forgot'?(resetToken?'Change password':'Continue'):'Sign in'}{!busy&&<ArrowRight size={15}/>}</button></form><div className="auth-switch">{mode==='login'?<>New to RecallCode? <button onClick={()=>{setMode('register');setError('');setNotice('')}}>Create an account</button></>:<>Already have an account? <button onClick={()=>{setMode('login');setError('');setNotice('')}}>Sign in</button></>}</div><div className="auth-privacy"><ShieldCheck size={13}/> Your code is never executed. AI review is optional.</div></section></div><footer className="auth-footer"><span>RecallCode · Your practice, your pace.</span><span>Your private workspace stays yours.</span></footer></main>
}
