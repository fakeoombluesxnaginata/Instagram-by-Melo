/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.download;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import app.morphe.extension.crimera.PikoUtils;
import app.morphe.extension.crimera.legacydownloader.DownloadRequest;
import app.morphe.extension.instagram.entity.DashVideoData;
import app.morphe.extension.instagram.entity.ImageResolution;
import app.morphe.extension.instagram.entity.MediaData;
import app.morphe.extension.instagram.entity.MediaInterface;
import app.morphe.extension.instagram.entity.VideoData;
import app.morphe.extension.instagram.entity.VideoResolution;
import app.morphe.extension.instagram.entity.VideoVariant;
import app.morphe.extension.instagram.utils.Pref;

final class DownloadSources {
    private DownloadSources() {}

    static List<VideoResolution> videoResolutions(MediaData media) throws Exception {
        List<VideoVariant> videos = new ArrayList<>();
        if (Pref.preferDashFormat()) videos.addAll(media.getDashVideos());
        List<VideoData> progressive = media.getVideoVariants();
        if (progressive != null) videos.addAll(progressive);
        return VideoResolution.group(videos);
    }

    static void addBestImageFallbacks(DownloadRequest request, MediaData media) {
        try {
            MediaInterface image = media.getBestImage();
            if (image != null && request.url != null && request.url.equals(image.getUrl())) {
                addImageFallbacks(request, media, image.getWidth(), image.getHeight());
                request.sameResolutionFallbacks = request.fallbackSources.size();
            }
        } catch (Exception | LinkageError ignored) {
            // The download can still use the selected image URL if fallback lookup fails.
        }
    }

    static void addFinalImageFallbacks(DownloadRequest request, MediaData mediaData,
                                              MediaInterface image) {
        if (image == null || request.fallbackUrl == null) return;
        try {
            if (!request.fallbackUrl.equals(image.getUrl())) return;
            DownloadRequest fallback = new DownloadRequest(request.fallbackUrl, request.subFolder, request.fileName);
            addImageFallbacks(fallback, mediaData, image.getWidth(), image.getHeight());
            Set<String> seen = new HashSet<>();
            seen.add(request.url);
            seen.add(request.fallbackUrl);
            for (DownloadRequest.Source source : request.fallbackSources) seen.add(source.url);
            fallback.fallbackSources.removeIf(source -> !seen.add(source.url));
            if (fallback.fallbackSources.isEmpty()) return;
            // Sources run before fallbackUrl, so move the original cover ahead of its new peers.
            request.fallbackSources.add(new DownloadRequest.Source(request.fallbackUrl, null));
            request.fallbackSources.addAll(fallback.fallbackSources);
            request.fallbackUrl = null;
        } catch (Exception | LinkageError ignored) {
            // Keep the legacy fallback if its dimensions or optional peers cannot be read.
        }
    }

    private static void addImageFallbacks(DownloadRequest request, MediaData mediaData,
                                          Integer width, Integer height) {
        if (request.url != null && request.url.equals(request.fallbackUrl)) request.fallbackUrl = null;
        if (width == null || height == null || width <= 0 || height <= 0) return;
        try {
            Set<String> seen = new HashSet<>();
            seen.add(request.url);
            seen.add(request.fallbackUrl);
            for (ImageResolution resolution : ImageResolution.group(mediaData.getImageVariants())) {
                if (!width.equals(resolution.getWidth()) || !height.equals(resolution.getHeight())) continue;
                for (String url : resolution.getCandidateUrls()) {
                    if (seen.add(url)) request.fallbackSources.add(new DownloadRequest.Source(url, null));
                }
                break;
            }
        } catch (Exception | LinkageError ignored) {
            // Keep the initial image and legacy fallback when alternatives cannot be read.
        }
    }

    static void addVideoSources(DownloadRequest request, MediaData post, MediaData media, MediaInterface selected) {
        boolean allowDash = Pref.preferDashFormat();
        boolean preferCompatible = Pref.compatibleVideoFormat();
        boolean convertToH264 = preferCompatible && Pref.convertVideoToH264();
        boolean preferQuality = allowDash && !preferCompatible && post.getKnownPostType() != null;
        try {
            List<VideoVariant> videos = new ArrayList<>();
            if (selected instanceof VideoResolution) {
                videos.addAll(((VideoResolution) selected).getCandidates());
                if (!allowDash) {
                    for (DashVideoData dash : media.getDashVideos()) {
                        if (dash.shortSide() == selected.shortSide()) videos.add(dash);
                    }
                }
            } else if (selected instanceof VideoVariant) {
                videos.add((VideoVariant) selected);
            } else {
                List<VideoData> progressive = media.getVideoVariants();
                if (progressive != null) videos.addAll(progressive);
                videos.addAll(media.getDashVideos());
            }
            List<VideoResolution> resolutions = VideoResolution.group(videos);
            if (preferCompatible) {
                // Keep best convertible SDR VP9/AV1 candidate before sorting H.264 first.
                if (convertToH264 && !resolutions.isEmpty() && !hasCompatibleH264(resolutions.get(0))) {
                    DashVideoData convertible = pickConvertibleCandidate(resolutions.get(0));
                    if (convertible != null) CompatibleVideoDownload.tag(request, convertible);
                }
                // Always prefer resolutions with SDR H.264 in qualitySources (direct save or conversion fallback).
                resolutions.sort((a, b) -> {
                    boolean aCompat = hasCompatibleH264(a);
                    boolean bCompat = hasCompatibleH264(b);
                    if (aCompat != bCompat) return aCompat ? -1 : 1;
                    return Integer.compare(b.shortSide(), a.shortSide());
                });
            }
            request.prepareQualitySources = () -> {
                int rank = 0;
                for (VideoResolution resolution : resolutions) {
                    List<VideoVariant> candidates = resolution.getCandidates();
                    if (candidates.size() > 1) {
                        for (VideoVariant candidate : candidates) {
                            if (!(candidate instanceof VideoData)) continue;
                            try (InputStream cached = request.localSource.open(candidate.getUrl())) {
                                ((VideoData) candidate).readCachedQuality(cached);
                            } catch (Exception | LinkageError ignored) {
                                // Quality is optional. Keep the URL even if its local header disappeared.
                            }
                        }
                    }
                    for (List<VideoVariant> tier : resolution.qualityTiers(preferQuality, preferCompatible)) {
                        for (VideoVariant candidate : tier) {
                            try {
                                DownloadRequest.Source source = new DownloadRequest.Source(candidate.getUrl(),
                                        candidate.getAudioUrl(), !allowDash && candidate instanceof DashVideoData);
                                if (preferQuality) request.addQualitySource(source, rank);
                                else request.qualitySources.add(source);
                            } catch (Exception | LinkageError ignored) {
                                // An unreadable rendition must not hide the other candidates.
                            }
                        }
                        rank++;
                    }
                }
                // Some posts expose a playable URL without a readable rendition list.
                if (request.url != null && !request.url.isEmpty()) {
                    request.qualitySources.add(new DownloadRequest.Source(request.url, request.audioUrl));
                }
            };
        } catch (Exception | LinkageError e) {
            PikoUtils.logger(e);
        }
    }

    private static boolean hasCompatibleH264(VideoResolution resolution) {
        for (VideoVariant candidate : resolution.getCandidates()) {
            if (VideoResolution.compatibilityRank(candidate) <= 1) return true;
        }
        return false;
    }

    /** Prefers SDR over HDR, VP9 over AV1, and skips Opus audio so WhatsApp/CapCut accept the output. */
    private static DashVideoData pickConvertibleCandidate(VideoResolution resolution) {
        DashVideoData best = null;
        int bestScore = Integer.MAX_VALUE;
        for (VideoVariant candidate : resolution.getCandidates()) {
            if (!(candidate instanceof DashVideoData)) continue;
            DashVideoData dash = (DashVideoData) candidate;
            if ("audio/opus".equals(dash.getAudioCodec())) continue;
            if (!VideoConvert.canConvert(dash)) continue;
            int score = (dash.isHdr() ? 10 : 0) + ("VP9".equals(dash.getVideoCodec()) ? 0 : 1);
            if (best == null || score < bestScore
                    || (score == bestScore && dash.getBitrate() > best.getBitrate())) {
                best = dash;
                bestScore = score;
            }
        }
        return best;
    }
}
