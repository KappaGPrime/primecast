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
