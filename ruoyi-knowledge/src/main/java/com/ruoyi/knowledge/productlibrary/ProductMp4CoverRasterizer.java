package com.ruoyi.knowledge.productlibrary;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import org.jcodec.api.specific.AVCMP4Adaptor;
import org.jcodec.codecs.h264.H264Utils;
import org.jcodec.codecs.h264.io.model.NALUnit;
import org.jcodec.codecs.h264.io.model.NALUnitType;
import org.jcodec.codecs.h264.io.model.SeqParameterSet;
import org.jcodec.common.DemuxerTrackMeta.Orientation;
import org.jcodec.common.io.BitReader;
import org.jcodec.common.io.NIOUtils;
import org.jcodec.common.model.ColorSpace;
import org.jcodec.containers.mp4.BoxFactory;
import org.jcodec.containers.mp4.boxes.Box;
import org.jcodec.containers.mp4.boxes.ChunkOffsets64Box;
import org.jcodec.containers.mp4.boxes.ChunkOffsetsBox;
import org.jcodec.containers.mp4.boxes.Header;
import org.jcodec.containers.mp4.boxes.MovieBox;
import org.jcodec.containers.mp4.boxes.NodeBox;
import org.jcodec.containers.mp4.boxes.SampleSizesBox;
import org.jcodec.containers.mp4.boxes.VideoSampleEntry;
import org.jcodec.containers.mp4.demuxer.CodecMP4DemuxerTrack;
import org.jcodec.scale.AWTUtil;

/** Decodes the time-zero image of a self-contained, non-fragmented AVC MP4. */
final class ProductMp4CoverRasterizer {
    private static final long MAX_FILE = 128L * 1024 * 1024;
    private static final int MAX_METADATA = 4 * 1024 * 1024;
    private static final int MAX_PACKET = 4 * 1024 * 1024;
    private static final int MAX_SAMPLES = 250_000;
    private static final Set<String> CONTAINERS = Set.of("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf");

    private ProductMp4CoverRasterizer() { }

    static BufferedImage firstFrame(Path input) throws IOException {
        try (var file = FileChannel.open(input, StandardOpenOption.READ);
                var jcodec = NIOUtils.readableChannel(input.toFile())) {
            Film film = readFilm(file);
            ByteBuffer retained = ByteBuffer.allocate(film.metadata().remaining());
            retainChildren("moov", film.metadata(), retained);
            retained.flip();
            MovieBox movie = (MovieBox) BoxFactory.getDefault().newBox(Header.createHeader("moov", retained.remaining() + 8L));
            movie.parse(retained);
            if (movie.getTracks().length != 1 || movie.getVideoTrack() == null) {
                throw unsupported();
            }

            var video = movie.getVideoTrack();
            var sizes = find(video, SampleSizesBox.class, "mdia.minf.stbl.stsz");
            var offsets = find(video, ChunkOffsetsBox.class, "mdia.minf.stbl.stco");
            var offsets64 = find(video, ChunkOffsets64Box.class, "mdia.minf.stbl.co64");
            if (sizes == null || (offsets == null) == (offsets64 == null)) {
                throw unsupported();
            }
            var chunks = offsets == null ? offsets64.getChunkOffsets() : offsets.getChunkOffsets();
            if (sizes.getDefaultSize() != 0 || sizes.getSizes().length == 0 || chunks.length == 0) {
                throw unsupported();
            }
            int packetSize = sizes.getSizes()[0];
            long offset = chunks[0];
            if (packetSize < 1 || packetSize > MAX_PACKET || offset < film.mediaStart()
                    || offset > film.mediaEnd() - packetSize) {
                throw unsupported();
            }

            var track = new CodecMP4DemuxerTrack(movie, video, jcodec);
            var config = H264Utils.parseAVCC((VideoSampleEntry) track.getSampleEntries()[0]);
            if (!checkSequence(H264Utils.avcCToAnnexB(config), false)) {
                throw unsupported();
            }
            var packet = track.getNextFrame(ByteBuffer.allocate(packetSize));
            if (packet == null || !packet.isKeyFrame() || packet.getPts() != 0 || packet.getDuration() <= 0
                    || !checkSequence(packet.getData(), true)) {
                throw unsupported();
            }
            var meta = track.getMeta();
            var decoder = new AVCMP4Adaptor(meta);
            var picture = decoder.decodeFrame(packet, decoder.allocatePicture());
            if (picture == null) {
                throw unsupported();
            }
            return orient(AWTUtil.toBufferedImage(picture), meta.getOrientation());
        } catch (RuntimeException malformed) {
            throw unsupported();
        }
    }

    private static boolean checkSequence(ByteBuffer annexB, boolean frameRequired) throws IOException {
        boolean sequenceFound = false;
        boolean pictureParametersFound = false;
        boolean frameFound = false;
        ByteBuffer source = annexB.duplicate();
        ByteBuffer unit;
        while ((unit = H264Utils.nextNALUnit(source)) != null) {
            var type = NALUnit.read(unit).type;
            if (type == NALUnitType.SPS) {
                validateSequencePrefix(parameterBits(unit, false));
                var sequence = H264Utils.readSPS(unit);
                long width = ((long) sequence.picWidthInMbsMinus1 + 1) * 16;
                long height = ((long) sequence.picHeightInMapUnitsMinus1 + 1) * (sequence.frameMbsOnlyFlag ? 16 : 32);
                if (width < 1 || height < 1 || width > 4096 || height > 4096 || width * height > 9_000_000
                        || sequence.bitDepthLumaMinus8 != 0 || sequence.bitDepthChromaMinus8 != 0
                        || (sequence.chromaFormatIdc != ColorSpace.YUV420
                        && sequence.chromaFormatIdc != ColorSpace.YUV420J)) {
                    return false;
                }
                sequenceFound = true;
            } else if (type == NALUnitType.PPS) {
                var bits = parameterBits(unit, false);
                boundedGolomb(bits, 255);
                boundedGolomb(bits, 31);
                bits.skip(2);
                boundedGolomb(bits, 0); // Flexible macroblock ordering is outside the cover decoder.
                boundedGolomb(bits, 31);
                boundedGolomb(bits, 31);
                pictureParametersFound = true;
            } else if (type == NALUnitType.IDR_SLICE && frameRequired) {
                var bits = parameterBits(unit, true);
                boundedGolomb(bits, 65_535);
                if (boundedGolomb(bits, 9) % 5 != 2) {
                    return false;
                }
                boundedGolomb(bits, 255);
                frameFound = true;
            } else if (type == null || type == NALUnitType.NON_IDR_SLICE || type == NALUnitType.SLICE_PART_A
                    || type == NALUnitType.SLICE_PART_B || type == NALUnitType.SLICE_PART_C) {
                return false;
            }
        }
        // The separately verified AVC configuration also supplies parameters when the frame omits them.
        return frameRequired ? frameFound : sequenceFound && pictureParametersFound;
    }

    private static BitReader parameterBits(ByteBuffer unit, boolean slicePrefix) throws IOException {
        if (!slicePrefix && unit.remaining() > 8192) {
            throw unsupported();
        }
        ByteBuffer data = unit.slice();
        if (slicePrefix && data.remaining() > 64) {
            data.limit(64);
        }
        ByteBuffer copy = ByteBuffer.allocate(data.remaining());
        copy.put(data).flip();
        H264Utils.unescapeNAL(copy);
        return BitReader.createBitReader(copy);
    }

    /** Check the variable-sized arrays before handing the sequence to the decoder. */
    private static void validateSequencePrefix(BitReader bits) throws IOException {
        int profile = bits.readNBit(8);
        bits.skip(16);
        boundedGolomb(bits, 31);
        if (profile == 100 || profile == 110 || profile == 122 || profile == 144) {
            if (boundedGolomb(bits, 3) != 1) {
                throw unsupported();
            }
            boundedGolomb(bits, 0);
            boundedGolomb(bits, 0);
            bits.skip(1);
            if (bits.readBool()) {
                for (int index = 0; index < 8; index++) {
                    if (bits.readBool()) {
                        SeqParameterSet.readScalingList(bits, index < 6 ? 16 : 64);
                    }
                }
            }
        }
        boundedGolomb(bits, 12);
        int order = boundedGolomb(bits, 2);
        if (order == 0) {
            boundedGolomb(bits, 12);
        } else if (order == 1) {
            bits.skip(1);
            boundedGolomb(bits, 1_048_575);
            boundedGolomb(bits, 1_048_575);
            int references = boundedGolomb(bits, 255);
            for (int index = 0; index < references; index++) {
                boundedGolomb(bits, 1_048_575);
            }
        }
        boundedGolomb(bits, 16);
        bits.skip(1);
        boundedGolomb(bits, 255);
        boundedGolomb(bits, 255);
        if (!bits.readBool()) {
            bits.skip(1);
        }
        bits.skip(1);
        if (bits.readBool()) {
            for (int index = 0; index < 4; index++) {
                boundedGolomb(bits, 4096);
            }
        }
        if (bits.readBool()) {
            validateVideoUsabilityPrefix(bits);
        }
    }

    private static void validateVideoUsabilityPrefix(BitReader bits) throws IOException {
        if (bits.readBool() && bits.readNBit(8) == 255) {
            bits.skip(32);
        }
        if (bits.readBool()) {
            bits.skip(1);
        }
        if (bits.readBool()) {
            bits.skip(4);
            if (bits.readBool()) {
                bits.skip(24);
            }
        }
        if (bits.readBool()) {
            boundedGolomb(bits, 5);
            boundedGolomb(bits, 5);
        }
        if (bits.readBool()) {
            bits.skip(65);
        }
        for (int index = 0; index < 2; index++) {
            if (bits.readBool()) {
                int schedules = boundedGolomb(bits, 31) + 1;
                bits.skip(8);
                for (int schedule = 0; schedule < schedules; schedule++) {
                    boundedGolomb(bits, Integer.MAX_VALUE);
                    boundedGolomb(bits, Integer.MAX_VALUE);
                    bits.skip(1);
                }
                bits.skip(20);
            }
        }
    }

    private static int boundedGolomb(BitReader bits, int upperLimit) throws IOException {
        int leadingZeros = 0;
        while (true) {
            if (bits.remaining() == 0) {
                throw unsupported();
            }
            if (bits.readBool()) {
                break;
            }
            if (++leadingZeros > 30) {
                throw unsupported();
            }
        }
        if (bits.remaining() < leadingZeros) {
            throw unsupported();
        }
        long value = (1L << leadingZeros) - 1 + bits.readNBit(leadingZeros);
        if (value > upperLimit) {
            throw unsupported();
        }
        return (int) value;
    }

    private static Film readFilm(FileChannel file) throws IOException {
        long length = file.size();
        if (length < 8 || length > MAX_FILE) {
            throw unsupported();
        }
        ByteBuffer metadata = null;
        boolean fileType = false;
        long mediaStart = -1;
        long mediaEnd = -1;
        for (int boxes = 0; file.position() < length && boxes < 128; boxes++) {
            ByteBuffer header = read(file, 8);
            long start = file.position() - 8;
            long size = Integer.toUnsignedLong(header.getInt());
            String type = type(header);
            if (size == 1) {
                size = read(file, 8).getLong();
            } else if (size == 0) {
                size = length - start;
            }
            long body = file.position();
            if (size < body - start || size > length - start || "moof".equals(type)) {
                throw unsupported();
            }
            long end = start + size;
            if ("ftyp".equals(type)) {
                fileType = true;
            } else if ("moov".equals(type)) {
                if (metadata != null || end - body > MAX_METADATA) {
                    throw unsupported();
                }
                metadata = read(file, Math.toIntExact(end - body));
            } else if ("mdat".equals(type)) {
                if (mediaStart != -1) {
                    throw unsupported();
                }
                mediaStart = body;
                mediaEnd = end;
            }
            file.position(end);
        }
        if (file.position() != length || !fileType || metadata == null || mediaStart == -1) {
            throw unsupported();
        }
        return new Film(metadata, mediaStart, mediaEnd);
    }

    // Pass only the decoding tables to JCodec. Unknown and ancillary boxes remain unused.
    private static void retainChildren(String parent, ByteBuffer source, ByteBuffer retained) throws IOException {
        while (source.hasRemaining()) {
            Atom atom = nextAtom(source);
            if (!allowed(parent).contains(atom.type())
                    || ("trak".equals(atom.type()) && !isVideoTrack(atom.body().duplicate()))) {
                continue;
            }
            if (CONTAINERS.contains(atom.type())) {
                int start = startAtom(retained, atom.type());
                retainChildren(atom.type(), atom.body(), retained);
                finishAtom(retained, start);
            } else if ("stsd".equals(atom.type())) {
                retainAvcDescription(atom.body(), retained);
            } else {
                validateLeaf(atom);
                int start = startAtom(retained, atom.type());
                retained.put(atom.body());
                finishAtom(retained, start);
            }
        }
    }

    private static Set<String> allowed(String parent) {
        return switch (parent) {
            case "moov" -> Set.of("mvhd", "trak");
            case "trak" -> Set.of("tkhd", "edts", "mdia");
            case "edts" -> Set.of("elst");
            case "mdia" -> Set.of("mdhd", "hdlr", "minf");
            case "minf" -> Set.of("vmhd", "dinf", "stbl");
            case "dinf" -> Set.of("dref");
            case "stbl" -> Set.of("stsd", "stts", "stsc", "stsz", "stco", "co64", "stss", "ctts");
            default -> Set.of();
        };
    }

    private static boolean isVideoTrack(ByteBuffer track) throws IOException {
        while (track.hasRemaining()) {
            Atom atom = nextAtom(track);
            if ("mdia".equals(atom.type())) {
                ByteBuffer media = atom.body();
                while (media.hasRemaining()) {
                    Atom child = nextAtom(media);
                    if ("hdlr".equals(child.type())) {
                        return "vide".equals(type(child.body().position(8)));
                    }
                }
            }
        }
        return false;
    }

    private static void retainAvcDescription(ByteBuffer description, ByteBuffer retained) throws IOException {
        int version = description.getInt();
        if (version != 0 || description.getInt() != 1) {
            throw unsupported();
        }
        Atom sample = nextAtom(description);
        ByteBuffer body = sample.body();
        if (!"avc1".equals(sample.type()) || body.remaining() < 78 || body.getShort(6) != 1 || description.hasRemaining()) {
            throw unsupported();
        }
        int entry = startAtom(retained, "stsd");
        retained.putInt(0).putInt(1);
        int avc = startAtom(retained, "avc1");
        retained.put(body.slice(0, 78));
        body.position(78);
        boolean configured = false;
        while (body.hasRemaining()) {
            Atom atom = nextAtom(body);
            if ("avcC".equals(atom.type())) {
                if (configured || atom.body().remaining() < 7 || atom.body().remaining() > 8192) {
                    throw unsupported();
                }
                configured = true;
                int start = startAtom(retained, "avcC");
                retained.put(atom.body());
                finishAtom(retained, start);
            }
        }
        if (!configured) {
            throw unsupported();
        }
        finishAtom(retained, avc);
        finishAtom(retained, entry);
    }

    private static void validateLeaf(Atom atom) throws IOException {
        var body = atom.body();
        switch (atom.type()) {
            case "dref" -> {
                ByteBuffer refs = body.duplicate();
                if (refs.getInt() != 0 || refs.getInt() != 1) {
                    throw unsupported();
                }
                Atom ref = nextAtom(refs);
                if ((!"url ".equals(ref.type()) && !"alis".equals(ref.type()))
                        || ref.body().remaining() != 4 || ref.body().getInt() != 1
                        || refs.hasRemaining()) {
                    throw unsupported();
                }
            }
            case "elst" -> validateCount(body, 4, 8, 12);
            case "stsz" -> {
                if (body.getInt(4) != 0) {
                    throw unsupported();
                }
                validateCount(body, 8, 12, 4);
            }
            case "stts", "ctts", "co64" -> validateCount(body, 4, 8, 8);
            case "stco", "stss" -> validateCount(body, 4, 8, 4);
            case "stsc" -> validateCount(body, 4, 8, 12);
            default -> { }
        }
    }

    private static void validateCount(ByteBuffer body, int countOffset, int tableOffset, int entrySize) throws IOException {
        int count = body.getInt(countOffset);
        if (count < 1 || count > MAX_SAMPLES || count * entrySize != body.remaining() - tableOffset) {
            throw unsupported();
        }
    }

    private static Atom nextAtom(ByteBuffer bytes) throws IOException {
        int start = bytes.position();
        long size = Integer.toUnsignedLong(bytes.getInt());
        String type = type(bytes);
        if (size == 1) {
            size = bytes.getLong();
        }
        int header = bytes.position() - start;
        if (size < header || size > bytes.limit() - start) {
            throw unsupported();
        }
        ByteBuffer payload = bytes.slice(bytes.position(), (int) size - header);
        bytes.position(start + (int) size);
        return new Atom(type, payload);
    }

    private static String type(ByteBuffer bytes) {
        byte[] four = new byte[4];
        bytes.get(four);
        return new String(four, StandardCharsets.ISO_8859_1);
    }

    private static int startAtom(ByteBuffer retained, String name) {
        int start = retained.position();
        retained.putInt(0).put(name.getBytes(StandardCharsets.ISO_8859_1));
        return start;
    }

    private static void finishAtom(ByteBuffer retained, int start) {
        retained.putInt(start, retained.position() - start);
    }

    private static ByteBuffer read(FileChannel file, int count) throws IOException {
        ByteBuffer data = ByteBuffer.allocate(count);
        while (data.hasRemaining()) {
            if (file.read(data) <= 0) {
                throw unsupported();
            }
        }
        return data.flip();
    }

    private static BufferedImage orient(BufferedImage source, Orientation orientation) {
        if (orientation == null || orientation == Orientation.D_0) {
            return source;
        }
        boolean quarterTurn = orientation == Orientation.D_90 || orientation == Orientation.D_270;
        var image = new BufferedImage(quarterTurn ? source.getHeight() : source.getWidth(),
                quarterTurn ? source.getWidth() : source.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            switch (orientation) {
                case D_90 -> { graphics.translate(image.getWidth(), 0); graphics.rotate(Math.PI / 2); }
                case D_180 -> { graphics.translate(image.getWidth(), image.getHeight()); graphics.rotate(Math.PI); }
                case D_270 -> { graphics.translate(0, image.getHeight()); graphics.rotate(-Math.PI / 2); }
                default -> { }
            }
            graphics.drawImage(source, 0, 0, null);
            return image;
        } finally {
            graphics.dispose();
        }
    }

    private static <T extends Box> T find(NodeBox parent, Class<T> type, String path) {
        return NodeBox.findFirstPath(parent, type, Box.path(path));
    }

    private static IOException unsupported() {
        return new IOException("MP4 cover source has no supported first video frame");
    }

    private record Film(ByteBuffer metadata, long mediaStart, long mediaEnd) { }
    private record Atom(String type, ByteBuffer body) { }
}
