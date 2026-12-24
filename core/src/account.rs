use crate::error::{CoreError, Result};
use crate::messages::CoreMessage;
use crate::http::{enc, Ctx};
use crate::json::{content, obj_of, str_of, Obj};
use crate::listener::{CoreListener, SecureStorage};
use crate::rt::{run, run_ok, spawn};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use tokio::sync::watch;

pub const ACCOUNT_BASE: &str = match option_env!("MONO_ACCOUNT_BASE") {
    Some(base) => base,
    None => "https://api.monochrome.st",
};
const VAULT_KEY: &str = "account";

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct AccountUser {
    pub id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub email: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub image: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(from = "crate::profile::ProfileWire")]
pub struct Profile {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub username: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub display_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub avatar_url: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub about: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub website: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub banner: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub status: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub lastfm_username: Option<String>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    #[uniffi(default)]
    pub favorite_albums: Vec<crate::profile::FavoriteAlbum>,
    #[serde(default, skip_serializing_if = "crate::profile::is_true")]
    #[uniffi(default = true)]
    pub public_playlists: bool,
    #[serde(default, skip_serializing_if = "crate::profile::is_true")]
    #[uniffi(default = true)]
    pub public_lastfm: bool,
}

impl Default for Profile {
    fn default() -> Self {
        Profile {
            username: None,
            display_name: None,
            avatar_url: None,
            about: None,
            website: None,
            banner: None,
            status: None,
            lastfm_username: None,
            favorite_albums: vec![],
            public_playlists: true,
            public_lastfm: true,
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct AccountState {
    pub signed_in: bool,
    pub user: Option<AccountUser>,
    pub profile: Option<Profile>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum AuthEvent {
    SignedIn { user: Option<AccountUser>, restored: bool },
    SignedOut { expired: bool },
    ProfileUpdated { user: Option<AccountUser>, profile: Option<Profile> },
}

#[derive(Debug, Clone, Copy, Default, PartialEq)]
enum Cause {
    #[default]
    None,
    Restored,
    Expired,
}

fn auth_event(prev: Option<&AccountState>, next: &AccountState, cause: Cause) -> Option<AuthEvent> {
    let was = prev.is_some_and(|p| p.signed_in);
    match (was, next.signed_in) {
        (false, true) => Some(AuthEvent::SignedIn { user: next.user.clone(), restored: cause == Cause::Restored }),
        (true, false) => Some(AuthEvent::SignedOut { expired: cause == Cause::Expired }),
        (true, true) => {
            let p = prev?;
            (p.user != next.user || p.profile != next.profile)
                .then(|| AuthEvent::ProfileUpdated { user: next.user.clone(), profile: next.profile.clone() })
        }
        (false, false) => None,
    }
}

#[derive(Serialize, Deserialize)]
struct StoredSession {
    token: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    user: Option<AccountUser>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    profile: Option<Profile>,
}

#[derive(Default)]
struct Inner {
    token: Option<String>,
    user: Option<AccountUser>,
    profile: Option<Profile>,
    last_callback: Option<String>,
    last_state: Option<AccountState>,
    cause: Cause,
}

#[derive(uniffi::Object)]
pub struct Account {
    ctx: Arc<Ctx>,
    storage: Arc<dyn SecureStorage>,
    listener: Arc<dyn CoreListener>,
    inner: Mutex<Inner>,
    user_id: watch::Sender<Option<String>>,
}

fn error_message(data: Option<&Value>, code: u16) -> String {
    let o = data.and_then(Value::as_object);
    let err = o.and_then(|o| o.get("error"));
    err.and_then(Value::as_object)
        .and_then(|e| str_of(e, "message"))
        .or_else(|| err.and_then(content))
        .or_else(|| o.and_then(|o| str_of(o, "message")))
        .unwrap_or_else(|| match code {
            401 => CoreMessage::InvalidCredentials.text(),
            429 => CoreMessage::TooManyAttempts.text(),
            _ => CoreMessage::SomethingWentWrong { code }.text(),
        })
}

fn parse_user(data: Option<&Value>) -> Option<AccountUser> {
    let root = data?.as_object()?;
    let u = obj_of(root, "user").or_else(|| root.contains_key("email").then_some(root))?;
    Some(AccountUser { id: str_of(u, "id")?, email: str_of(u, "email"), name: str_of(u, "name"), image: str_of(u, "image") })
}

fn callback_params(raw: &str) -> Option<(String, String, Option<String>)> {
    let u = url::Url::parse(raw).ok()?;
    if u.scheme() != "monochrome" || u.host_str() != Some("auth-callback") {
        return None;
    }
    Some((raw.to_string(), u.query().unwrap_or_default().to_string(), u.fragment().map(String::from)))
}

fn params(s: &str) -> HashMap<String, String> {
    let mut m = HashMap::new();
    for (k, v) in form_urlencoded::parse(s.as_bytes()) {
        m.entry(k.into_owned()).or_insert_with(|| v.into_owned());
    }
    m
}

impl Account {
    pub fn new(ctx: Arc<Ctx>, storage: Arc<dyn SecureStorage>, listener: Arc<dyn CoreListener>) -> Arc<Self> {
        let a = Arc::new(Account { ctx, storage, listener, inner: Mutex::default(), user_id: watch::channel(None).0 });
        let me = a.clone();
        spawn(async move {
            let stored = me.storage.read(VAULT_KEY.into()).and_then(|s| serde_json::from_str::<StoredSession>(&s).ok());
            let Some(stored) = stored else { return };
            {
                let mut i = me.inner.lock().unwrap();
                if i.token.is_some() {
                    return;
                }
                i.token = Some(stored.token);
                i.profile = stored.profile;
                i.user = stored.user;
                i.cause = Cause::Restored;
            }
            me.changed();
            me.refresh_inner().await;
        });
        a
    }

    pub fn subscribe_user(&self) -> watch::Receiver<Option<String>> {
        self.user_id.subscribe()
    }

    pub fn user_id(&self) -> Option<String> {
        self.inner.lock().unwrap().user.as_ref().map(|u| u.id.clone())
    }

    fn changed(&self) {
        let state = {
            let mut i = self.inner.lock().unwrap();
            let s = AccountState { signed_in: i.token.is_some(), user: i.user.clone(), profile: i.profile.clone() };
            let cause = std::mem::take(&mut i.cause);
            if i.last_state.as_ref() == Some(&s) {
                None
            } else {
                let event = auth_event(i.last_state.as_ref(), &s, cause);
                i.last_state = Some(s.clone());
                Some((s, event))
            }
        };
        if let Some((s, event)) = state {
            let id = s.user.as_ref().map(|u| u.id.clone());
            self.user_id.send_if_modified(|cur| {
                if *cur == id {
                    false
                } else {
                    *cur = id;
                    true
                }
            });
            self.listener.on_account(s);
            if let Some(e) = event {
                self.listener.on_auth_event(e);
            }
        }
    }

    fn persist(&self) {
        let value = {
            let i = self.inner.lock().unwrap();
            i.token.as_ref().and_then(|t| {
                serde_json::to_string(&StoredSession { token: t.clone(), user: i.user.clone(), profile: i.profile.clone() }).ok()
            })
        };
        self.storage.write(VAULT_KEY.into(), value);
    }

    fn mutate(&self, f: impl FnOnce(&mut Inner)) {
        f(&mut self.inner.lock().unwrap());
        self.persist();
        self.changed();
    }

    fn set_session(&self, token: String, user: Option<AccountUser>) {
        self.mutate(|i| {
            i.token = Some(token);
            i.user = user;
        })
    }

    fn clear(&self, expired: bool) {
        self.mutate(|i| {
            i.cause = if expired { Cause::Expired } else { Cause::None };
            i.token = None;
            i.user = None;
            i.profile = None;
        })
    }

    pub(crate) fn message(&self, m: impl Into<String>) {
        self.listener.on_account_message(m.into());
    }

    fn token(&self) -> Option<String> {
        self.inner.lock().unwrap().token.clone()
    }

    pub(crate) fn bearer(&self) -> Option<String> {
        self.token()
    }

    pub(crate) async fn request(&self, method: &str, path: &str, body: Option<Value>, auth: bool) -> Result<Option<Value>> {
        let m = reqwest::Method::from_bytes(method.as_bytes()).map_err(|e| CoreError::Internal(e.to_string()))?;
        let mut req = self
            .ctx
            .http
            .request(m, format!("{ACCOUNT_BASE}{path}"))
            .header("Accept", "application/json")
            .header("Cache-Control", "no-cache");
        if auth {
            if let Some(t) = self.token() {
                req = req.header("Authorization", format!("Bearer {t}"));
            }
        }
        let payload = match body {
            Some(b) => Some(serde_json::to_string(&b)?),
            None if method == "GET" => None,
            None => Some("{}".to_string()),
        };
        if let Some(p) = payload {
            req = req.header("Content-Type", "application/json; charset=utf-8").body(p);
        }
        let res = req.send().await?;
        let code = res.status();
        let text = res.text().await?;
        let parsed = if text.trim().is_empty() { None } else { serde_json::from_str::<Value>(&text).ok() };
        if !code.is_success() {
            return Err(CoreError::api(code.as_u16(), error_message(parsed.as_ref(), code.as_u16())));
        }
        Ok(parsed)
    }

    pub(crate) async fn refresh_inner(&self) {
        if self.token().is_none() {
            return;
        }
        match self.request("GET", "/api/me", None, true).await {
            Ok(v) => {
                if let Some(u) = parse_user(v.as_ref()) {
                    self.mutate(|i| i.user = Some(u));
                }
            }
            Err(CoreError::Api { code: 401, .. }) => {
                self.clear(true);
                self.message(CoreMessage::SessionExpired);
            }
            Err(_) => {}
        }
    }

    pub(crate) fn set_profile_inner(&self, p: Option<Profile>) {
        self.mutate(|i| i.profile = p)
    }

    async fn sign_in_inner(&self, email: String, password: String) -> Result<()> {
        let res = self
            .request("POST", "/api/auth/sign-in/email", Some(json!({"email": email.trim(), "password": password})), false)
            .await?;
        let t = res.as_ref().and_then(Value::as_object).and_then(|o| str_of(o, "token"));
        let Some(t) = t else { return Err(CoreError::msg(CoreMessage::VerifyEmail)) };
        self.set_session(t, parse_user(res.as_ref()));
        self.refresh_inner().await;
        Ok(())
    }

    async fn sign_up_inner(&self, email: String, password: String) -> Result<bool> {
        let clean = email.trim();
        let name = clean.split('@').next().unwrap_or_default();
        let res = self
            .request("POST", "/api/auth/sign-up/email", Some(json!({"email": clean, "password": password, "name": name})), false)
            .await?;
        let Some(t) = res.as_ref().and_then(Value::as_object).and_then(|o| str_of(o, "token")) else { return Ok(false) };
        self.set_session(t, parse_user(res.as_ref()));
        self.refresh_inner().await;
        Ok(true)
    }

    async fn social_inner(&self, provider: String) -> Result<String> {
        let cb = native_callback();
        let res = self
            .request(
                "POST",
                "/api/auth/sign-in/social",
                Some(json!({"provider": provider, "callbackURL": cb, "errorCallbackURL": cb, "disableRedirect": true})),
                false,
            )
            .await?;
        let res = res.as_ref().and_then(Value::as_object);
        let data = res.and_then(|o| obj_of(o, "data"));
        let get = |o: Option<&Obj>, k: &str| o.and_then(|o| str_of(o, k));
        [
            get(res, "url"),
            get(data, "url"),
            get(res, "redirectURL"),
            get(res, "redirectUrl"),
            get(data, "redirectURL"),
            get(data, "redirectUrl"),
        ]
        .into_iter()
        .flatten()
        .find(|u| u.starts_with("https://") || u.starts_with("http://"))
        .ok_or_else(|| CoreError::msg(CoreMessage::SignInStartFailed))
    }

    async fn update_profile_inner(&self, fields: HashMap<String, String>) -> Result<()> {
        let body: serde_json::Map<String, Value> = fields.iter().map(|(k, v)| (k.clone(), Value::String(v.clone()))).collect();
        let res = self.request("PATCH", "/api/me/profile", Some(Value::Object(body)), true).await?;
        let res = res.as_ref().and_then(Value::as_object);
        let cur = self.inner.lock().unwrap().profile.clone().unwrap_or_default();
        let pick = |k: &str, c: Option<String>| res.and_then(|o| str_of(o, k)).or_else(|| fields.get(k).cloned()).or(c);
        self.set_profile_inner(Some(Profile {
            username: pick("username", cur.username.clone()),
            display_name: pick("display_name", cur.display_name.clone()),
            avatar_url: pick("avatar_url", cur.avatar_url.clone()),
            about: pick("about", cur.about.clone()),
            website: pick("website", cur.website.clone()),
            ..cur
        }));
        Ok(())
    }

    async fn username_taken_inner(&self, username: String) -> Result<bool> {
        match self.request("GET", &format!("/api/users/{}", enc(&username).replace('+', "%20")), None, false).await {
            Ok(_) => Ok(true),
            Err(CoreError::Api { code: 404, .. }) => Ok(false),
            Err(e) => Err(e),
        }
    }
}

#[uniffi::export]
impl Account {
    pub fn state(&self) -> AccountState {
        let i = self.inner.lock().unwrap();
        AccountState { signed_in: i.token.is_some(), user: i.user.clone(), profile: i.profile.clone() }
    }

    pub fn signed_in(&self) -> bool {
        self.token().is_some()
    }

    pub fn set_profile(&self, profile: Option<Profile>) {
        self.set_profile_inner(profile)
    }

    pub async fn sign_in(self: Arc<Self>, email: String, password: String) -> Result<()> {
        run(async move { self.sign_in_inner(email, password).await }).await
    }

    pub async fn sign_up(self: Arc<Self>, email: String, password: String) -> Result<bool> {
        run(async move { self.sign_up_inner(email, password).await }).await
    }

    pub async fn request_password_reset(self: Arc<Self>, email: String) -> Result<()> {
        run(async move {
            self.request(
                "POST",
                "/api/auth/request-password-reset",
                Some(json!({"email": email.trim(), "redirectTo": "https://monochrome.st/reset-password"})),
                false,
            )
            .await
            .map(|_| ())
        })
        .await
    }

    pub async fn social_sign_in_url(self: Arc<Self>, provider: String) -> Result<String> {
        run(async move { self.social_inner(provider).await }).await
    }

    pub fn handle_callback(self: Arc<Self>, uri: String) -> bool {
        let Some((raw, query, fragment)) = callback_params(&uri) else { return false };
        {
            let mut i = self.inner.lock().unwrap();
            if i.last_callback.as_deref() == Some(raw.as_str()) {
                return true;
            }
            i.last_callback = Some(raw);
        }
        let q = params(&query);
        let p = if q.contains_key("secret") || q.contains_key("error") { Some(q) } else { fragment.map(|f| params(&f)) };
        let Some(p) = p else { return true };
        if let Some(error) = p.get("error") {
            let desc = p.get("error_description").unwrap_or(error);
            self.message(CoreMessage::SignInFailed { reason: desc.replace('_', " ") });
        } else if let Some(secret) = p.get("secret").filter(|s| !s.trim().is_empty()) {
            self.set_session(secret.clone(), None);
            let me = self.clone();
            spawn(async move {
                me.refresh_inner().await;
                let (no_user, has_token) = {
                    let i = me.inner.lock().unwrap();
                    (i.user.is_none(), i.token.is_some())
                };
                if no_user && has_token {
                    me.message(CoreMessage::AccountLoadFailed);
                }
            });
        }
        true
    }

    pub async fn refresh(self: Arc<Self>) {
        run_ok(async move { self.refresh_inner().await }).await
    }

    pub async fn sign_out(self: Arc<Self>) {
        run_ok(async move {
            let _ = self.request("POST", "/api/auth/sign-out", None, true).await;
            self.clear(false);
        })
        .await
    }

    pub async fn update_profile(self: Arc<Self>, fields: HashMap<String, String>) -> Result<()> {
        run(async move { self.update_profile_inner(fields).await }).await
    }

    pub async fn is_username_taken(self: Arc<Self>, username: String) -> Result<bool> {
        run(async move { self.username_taken_inner(username).await }).await
    }
}

#[uniffi::export]
pub fn native_callback() -> String {
    format!("{ACCOUNT_BASE}/api/native/oauth/callback")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn errors_and_users() {
        assert_eq!(error_message(Some(&json!({"error": {"message": "Bad"}})), 400), "Bad");
        assert_eq!(error_message(Some(&json!({"error": "Nope"})), 400), "Nope");
        assert_eq!(error_message(Some(&json!({"message": "M"})), 400), "M");
        assert_eq!(error_message(None, 401), "Invalid email or password");
        assert_eq!(error_message(None, 500), "Something went wrong (500)");
        let u = parse_user(Some(&json!({"user": {"id": "1", "email": "a@b"}}))).unwrap();
        assert_eq!(u.email.as_deref(), Some("a@b"));
        assert!(parse_user(Some(&json!({"id": "1"}))).is_none());
        assert_eq!(parse_user(Some(&json!({"id": "2", "email": null}))).unwrap().id, "2");
    }

    #[test]
    fn callback_parsing() {
        let (_, q, f) = callback_params("monochrome://auth-callback?a=1#secret=x%20y&error=").unwrap();
        assert_eq!(q, "a=1");
        let p = params(&f.unwrap());
        assert_eq!(p["secret"], "x y");
        assert!(callback_params("https://auth-callback?secret=1").is_none());
    }

    #[test]
    fn stored_session_shape() {
        let s = StoredSession {
            token: "t".into(),
            user: Some(AccountUser { id: "1".into(), email: None, name: None, image: None }),
            profile: Some(Profile { display_name: Some("D".into()), ..Default::default() }),
        };
        assert_eq!(serde_json::to_string(&s).unwrap(), r#"{"token":"t","user":{"id":"1"},"profile":{"display_name":"D"}}"#);
    }

    #[test]
    fn auth_events() {
        let out = AccountState::default();
        let user = AccountUser { id: "1".into(), email: None, name: None, image: None };
        let inn = AccountState { signed_in: true, user: Some(user.clone()), profile: None };
        assert_eq!(auth_event(None, &out, Cause::None), None);
        assert_eq!(auth_event(None, &inn, Cause::Restored), Some(AuthEvent::SignedIn { user: Some(user.clone()), restored: true }));
        assert_eq!(auth_event(Some(&out), &inn, Cause::None), Some(AuthEvent::SignedIn { user: Some(user.clone()), restored: false }));
        assert_eq!(auth_event(Some(&inn), &out, Cause::Expired), Some(AuthEvent::SignedOut { expired: true }));
        let p = Some(Profile { username: Some("u".into()), ..Default::default() });
        let upd = AccountState { profile: p.clone(), ..inn.clone() };
        assert_eq!(auth_event(Some(&inn), &upd, Cause::None), Some(AuthEvent::ProfileUpdated { user: Some(user), profile: p }));
        assert_eq!(auth_event(Some(&inn), &inn, Cause::None), None);
    }
}
