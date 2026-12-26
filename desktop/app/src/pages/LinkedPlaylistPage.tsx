import { useMutation } from '@tanstack/react-query';
import { ListPlus, Trash2 } from 'lucide-react';
import { useEffect, useState } from 'react';
import { useNavigate, useParams } from 'react-router';
import { useTrackListControls } from '@/components/music/AlbumActions';
import { DetailHeader, detailButton } from '@/components/music/DetailHeader';
import { playList, shuffleList } from '@/components/music/play';
import { EmptyState } from '@/components/music/States';
import { TrackList } from '@/components/music/TrackList';
import { matchList, remove, useSavedLists, type SavedList } from '@/data/links/savedLists';
import { createPlaylist } from '@/data/music/api';
import { useSignedIn } from '@/data/music/queries';
import type { HeaderInfo } from '@/data/music/types';
import { useArtworkColor } from '@/lib/artworkColor';
import { usePageTint } from '@/lib/usePageTint';
import { detailFooter } from './pageStyles';

/** A playlist that came from a link. Its songs fill in as they are found on YouTube Music. */
export default function LinkedPlaylistPage() {
  const id = useParams().id ?? '';
  const list = useSavedLists((s) => s.lists.find((one) => one.id === id));
  return list ? <Linked key={id} list={list} /> : <EmptyState title="This playlist was removed" detail="Paste its link again to bring it back." />;
}

function Linked({ list }: { list: SavedList }) {
  const navigate = useNavigate();
  const refused = useSavedLists((s) => s.refused);
  const { sortedTracks, playableTracks } = useTrackListControls(list.rows);
  const cover = playableTracks[0]?.thumbnail ?? list.rows.find((r) => r.thumbnail)?.thumbnail ?? null;
  usePageTint(useArtworkColor(cover));
  // Carries on with what an earlier visit, or a dropped connection, left waiting.
  useEffect(() => void matchList(list.id), [list.id]);

  const waiting = list.rows.filter((t) => t.unavailable === 'matching').length;
  const missing = list.rows.filter((t) => t.unavailable === 'missing').length;
  const info: HeaderInfo = {
    title: list.name,
    subtitle: `From ${list.service}`,
    meta: [
      `${list.rows.length} ${list.rows.length === 1 ? 'song' : 'songs'}`,
      waiting ? `finding on YouTube Music, ${list.rows.length - waiting} of ${list.rows.length}` : null,
      !waiting && missing ? `${missing} not found` : null,
    ]
      .filter(Boolean)
      .join(' • '),
    description: refused ? 'YouTube Music is turning searches down for a moment. The rest will follow.' : list.cutShort ? `${list.service} only showed the beginning of this playlist.` : null,
    thumbnail: cover,
    artists: [],
    explicit: false,
    library: null,
  };
  const context = { source: { title: list.name, type: 'playlist' as const, id: `link:${list.id}` } };

  return (
    <>
      <DetailHeader
        info={info}
        source={context.source}
        canPlay={playableTracks.length > 0}
        onPlay={() => playList(playableTracks, 0, context)}
        onShuffle={() => shuffleList(playableTracks, context)}
        extra={<ToYouTube list={list} videoIds={playableTracks.map((t) => t.videoId)} ready={!waiting} />}
        rightActions={
          <Twice
            label="Remove from this computer"
            sure="Remove"
            icon={<Trash2 size={17} strokeWidth={2.2} />}
            onSure={() => {
              navigate('/import');
              remove(list.id);
            }}
          />
        }
      />
      <TrackList tracks={sortedTracks} variant="playlist" source={context.source} />
      <footer className={detailFooter}>
        <p>From {list.service}, saved on this computer. Songs are matched to YouTube Music by title, artist and length.</p>
      </footer>
    </>
  );
}

/** A round button that asks once more before it does something. */
function Twice({ label, sure, icon, onSure, disabled }: { label: string; sure: string; icon: React.ReactNode; onSure: () => void; disabled?: boolean }) {
  const [asking, setAsking] = useState(false);
  return (
    <button
      className={asking ? detailButton.pill : detailButton.circle}
      aria-label={asking ? sure : label}
      title={label}
      disabled={disabled}
      onClick={() => (asking ? (setAsking(false), onSure()) : setAsking(true))}
      onBlur={() => setAsking(false)}
    >
      {icon}
      {asking && <span>{sure}</span>}
    </button>
  );
}

/** Also keeps it as a private playlist in the listener's own YouTube account. */
function ToYouTube({ list, videoIds, ready }: { list: SavedList; videoIds: string[]; ready: boolean }) {
  const signedIn = useSignedIn();
  const navigate = useNavigate();
  const create = useMutation({
    mutationFn: () => createPlaylist(list.name, videoIds, `Imported from ${list.service} with Appy Music`),
    onSuccess: (id) => navigate(`/playlist/${encodeURIComponent(`VL${id}`)}`),
  });
  if (!signedIn) return null;
  const label = !ready ? 'Save to YouTube Music (still finding songs)' : create.isPending ? 'Saving…' : create.isError ? 'That failed. Try again' : 'Save to YouTube Music';
  return <Twice label={label} sure={`Make a private playlist of ${videoIds.length} songs`} icon={<ListPlus size={18} strokeWidth={2.2} />} disabled={!ready || !videoIds.length || create.isPending} onSure={() => create.mutate()} />;
}
