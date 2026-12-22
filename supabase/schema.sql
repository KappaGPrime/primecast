-- Prime Broadcaster: schema del database Supabase
-- Da incollare una sola volta in Supabase -> SQL Editor -> New query -> Run.
-- Si può rieseguire senza problemi: non cancella dati.

-- Raccolte di scene di ogni utente (una riga per nome di raccolta)
create table if not exists public.collections (
  user_id    uuid        not null default auth.uid() references auth.users (id) on delete cascade,
  name       text        not null check (char_length(name) between 1 and 200),
  device     text,
  size       bigint      not null default 0,
  data       jsonb       not null,
  updated_at timestamptz not null default now(),
  primary key (user_id, name)
);

alter table public.collections enable row level security;

-- Ognuno vede e modifica solo le proprie raccolte
drop policy if exists "collections_select_own" on public.collections;
create policy "collections_select_own" on public.collections
  for select to authenticated using ((select auth.uid()) = user_id);

drop policy if exists "collections_insert_own" on public.collections;
create policy "collections_insert_own" on public.collections
  for insert to authenticated with check ((select auth.uid()) = user_id);

drop policy if exists "collections_update_own" on public.collections;
create policy "collections_update_own" on public.collections
  for update to authenticated using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

drop policy if exists "collections_delete_own" on public.collections;
create policy "collections_delete_own" on public.collections
  for delete to authenticated using ((select auth.uid()) = user_id);

grant select, insert, update, delete on public.collections to authenticated;

-- Contenitore privato per i file usati dalle scene (immagini, video, suoni...)
-- Percorso dei file: <id utente>/<impronta sha256>.<estensione>
insert into storage.buckets (id, name, public, file_size_limit)
values ('files', 'files', false, 52428800)
on conflict (id) do nothing;

drop policy if exists "files_select_own" on storage.objects;
create policy "files_select_own" on storage.objects
  for select to authenticated
  using (bucket_id = 'files' and (storage.foldername(name))[1] = (select auth.uid())::text);

drop policy if exists "files_insert_own" on storage.objects;
create policy "files_insert_own" on storage.objects
  for insert to authenticated
  with check (bucket_id = 'files' and (storage.foldername(name))[1] = (select auth.uid())::text);

drop policy if exists "files_update_own" on storage.objects;
create policy "files_update_own" on storage.objects
  for update to authenticated
  using (bucket_id = 'files' and (storage.foldername(name))[1] = (select auth.uid())::text);

drop policy if exists "files_delete_own" on storage.objects;
create policy "files_delete_own" on storage.objects
  for delete to authenticated
  using (bucket_id = 'files' and (storage.foldername(name))[1] = (select auth.uid())::text);

-- ------------------------------------------------------------------------------------------
-- Telefoni (fase 2): dove trovare il telefono sulla rete locale mentre trasmette a OBS.
-- Il telefono aggiorna la sua riga ogni 10 secondi; il plugin legge solo i telefoni dello stesso account.

create table if not exists public.phones (
  user_id     uuid        not null default auth.uid() references auth.users (id) on delete cascade,
  device_id   text        not null check (char_length(device_id) between 8 and 64),
  name        text        not null default 'Telefono' check (char_length(name) <= 100),
  ips         text[]      not null default '{}',
  port        integer     not null default 0,
  passphrase  text        not null default '',
  mode        text        not null default '',
  streaming   boolean     not null default false,
  app_version text,
  updated_at  timestamptz not null default now(),
  primary key (user_id, device_id)
);

alter table public.phones enable row level security;

drop policy if exists "phones_select_own" on public.phones;
create policy "phones_select_own" on public.phones
  for select to authenticated using ((select auth.uid()) = user_id);

drop policy if exists "phones_insert_own" on public.phones;
create policy "phones_insert_own" on public.phones
  for insert to authenticated with check ((select auth.uid()) = user_id);

drop policy if exists "phones_update_own" on public.phones;
create policy "phones_update_own" on public.phones
  for update to authenticated using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);

drop policy if exists "phones_delete_own" on public.phones;
create policy "phones_delete_own" on public.phones
  for delete to authenticated using ((select auth.uid()) = user_id);

grant select, insert, update, delete on public.phones to authenticated;

-- L'ora la mette sempre il server (gli orologi di telefono e PC possono essere sfasati).
create or replace function public.phones_touch() returns trigger
language plpgsql set search_path = '' as $$
begin
  new.updated_at := now();
  return new;
end;
$$;

drop trigger if exists phones_touch on public.phones;
create trigger phones_touch before insert or update on public.phones
  for each row execute function public.phones_touch();

-- Elenco dei telefoni dell'utente con i secondi passati dall'ultimo segnale.
create or replace function public.my_phones()
returns table (
  device_id text, name text, ips text[], port integer, passphrase text,
  mode text, streaming boolean, app_version text, age_seconds double precision
)
language sql stable security invoker set search_path = '' as $$
  select p.device_id, p.name, p.ips, p.port, p.passphrase, p.mode, p.streaming, p.app_version,
         extract(epoch from (now() - p.updated_at))::double precision
  from public.phones p
  where p.user_id = (select auth.uid())
  order by p.updated_at desc;
$$;

revoke all on function public.my_phones() from public, anon;
grant execute on function public.my_phones() to authenticated;

-- ------------------------------------------------------------------------------------------
-- Regia dal telefono (fase 3): chi può comandare l'OBS di chi, con quali permessi.
-- Il proprietario aggiunge un regista con il suo nome Twitch; il regista vede la riga solo se
-- è il suo nome (quello con cui ha fatto l'accesso con Twitch).

-- Il nome si legge solo da dati che l'utente non può cambiarsi: l'identità confermata da Twitch, oppure (Kick e
-- YouTube) quello scritto dal nostro server all'accesso. Mai da user_metadata, che ognuno può riscrivere.
create or replace function public.my_twitch_login() returns text
language sql stable security definer set search_path = '' as $$
  select lower(coalesce(
    (select i.identity_data ->> 'name' from auth.identities i
      where i.user_id = auth.uid() and i.provider = 'twitch' limit 1),
    auth.jwt() -> 'app_metadata' ->> 'platform_login',
    ''));
$$;
revoke all on function public.my_twitch_login() from public, anon;
grant execute on function public.my_twitch_login() to authenticated;

create table if not exists public.regia_access (
  owner_id     uuid        not null default auth.uid() references auth.users (id) on delete cascade,
  member_login text        not null check (member_login = lower(member_login) and char_length(member_login) between 1 and 50),
  owner_name   text        not null default '',
  owner_login  text        not null default '',
  perms        jsonb       not null default '{}'::jsonb,
  created_at   timestamptz not null default now(),
  primary key (owner_id, member_login)
);

alter table public.regia_access enable row level security;

drop policy if exists "regia_owner_all" on public.regia_access;
create policy "regia_owner_all" on public.regia_access
  for all to authenticated
  using ((select auth.uid()) = owner_id) with check ((select auth.uid()) = owner_id);

drop policy if exists "regia_member_read" on public.regia_access;
create policy "regia_member_read" on public.regia_access
  for select to authenticated using (member_login = (select public.my_twitch_login()));

grant select, insert, update, delete on public.regia_access to authenticated;
