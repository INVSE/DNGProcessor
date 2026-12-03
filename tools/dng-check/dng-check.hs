{-# LANGUAGE OverloadedStrings #-}
{-# LANGUAGE LambdaCase #-}
-- dng-check: structural and DNG conformance checker for TIFF/DNG files.
-- Dev-only tool. Not shipped in the APK, no network, no telemetry.
--
-- Build:  ghc -O2 -o dng-check dng-check.hs
-- Usage:  ./dng-check [--json] [--summary] [--strict] file.dng ...
--
-- Exit codes: 0 ok, 1 warnings under --strict, 2 structural/parse errors.

module Main (main) where

import qualified Data.ByteString as B
import qualified Data.ByteString.Char8 as BC
import Data.Word (Word8, Word16, Word32)
import Data.Int (Int8, Int16, Int32)
import Data.Bits ((.|.), shiftL, shiftR, (.&.))
import Data.List (intercalate, sortOn, nub, foldl')
import qualified Data.Set as Set
import qualified Data.Map.Strict as Map
import System.Environment (getArgs)
import System.Exit (exitWith, ExitCode(..))
import System.IO (hPutStrLn, stderr)
import System.Directory (doesFileExist)
import Control.Monad (when, unless, forM_)
import Data.Maybe (fromMaybe, isJust, listToMaybe, maybeToList)
import Numeric (showHex)
import Data.Char (ord, toUpper)
import GHC.Float (castWord32ToFloat)

version :: String
version = "0.1.0"

-- ---------------------------------------------------------------- types

data Endian = LE | BE deriving (Eq, Show)

data Ctx = Ctx { cFile :: !B.ByteString, cEndian :: !Endian }

fileSize :: Ctx -> Int
fileSize = B.length . cFile

data Sev = SevInfo | SevWarn | SevErr deriving (Eq, Ord, Show)

sevRank :: Sev -> Int
sevRank SevErr = 0
sevRank SevWarn = 1
sevRank SevInfo = 2

sevS :: Sev -> String
sevS SevErr = "ERROR"
sevS SevWarn = "WARN"
sevS SevInfo = "INFO"

data Issue = Issue
  { iSev :: !Sev
  , iCode :: String
  , iWhere :: String
  , iMsg :: String
  } deriving (Eq, Show)

mkIssue :: Sev -> String -> String -> String -> Issue
mkIssue = Issue

data Entry = Entry
  { eTag :: !Word16
  , eType :: !Word16
  , eCount :: !Word32
  , ePos :: !Int
  , eValue :: Maybe B.ByteString
  , eOutOfLine :: !Bool
  } deriving (Show)

data IFD = IFD
  { ifdLabel :: String
  , ifdOffset :: Int
  , ifdEntries :: [Entry]
  } deriving (Show)

data Acc = Acc
  { accIssues :: [Issue]
  , accIfds :: [IFD]
  , accVisited :: Set.Set Int
  }

-- ---------------------------------------------------------------- reads

byteAt :: Ctx -> Int -> Maybe Word8
byteAt c i
  | i < 0 || i >= fileSize c = Nothing
  | otherwise = Just (B.index (cFile c) i)

u16At :: Ctx -> Int -> Maybe Word16
u16At c i = do
  a <- byteAt c i
  b <- byteAt c (i + 1)
  pure $ case cEndian c of
    LE -> fromIntegral a .|. (fromIntegral b `shiftL` 8)
    BE -> (fromIntegral a `shiftL` 8) .|. fromIntegral b

u32At :: Ctx -> Int -> Maybe Word32
u32At c i = do
  a <- byteAt c i
  b <- byteAt c (i + 1)
  d <- byteAt c (i + 2)
  e <- byteAt c (i + 3)
  let w = fromIntegral :: Word8 -> Word32
  pure $ case cEndian c of
    LE -> w a .|. (w b `shiftL` 8) .|. (w d `shiftL` 16) .|. (w e `shiftL` 24)
    BE -> (w a `shiftL` 24) .|. (w b `shiftL` 16) .|. (w d `shiftL` 8) .|. w e

-- | Safe slice; bounds computed in Integer to avoid Int overflow.
bytesAt :: Ctx -> Int -> Int -> Maybe B.ByteString
bytesAt c i n
  | i < 0 || n < 0 = Nothing
  | toInteger i + toInteger n > toInteger (fileSize c) = Nothing
  | otherwise = Just (B.take n (B.drop i (cFile c)))

bsU16 :: Endian -> B.ByteString -> Int -> Maybe Word16
bsU16 en v i
  | i < 0 || i + 2 > B.length v = Nothing
  | otherwise = do
      let a = B.index v i
          b = B.index v (i + 1)
      pure $ case en of
        LE -> fromIntegral a .|. (fromIntegral b `shiftL` 8)
        BE -> (fromIntegral a `shiftL` 8) .|. fromIntegral b

bsU32 :: Endian -> B.ByteString -> Int -> Maybe Word32
bsU32 en v i
  | i < 0 || i + 4 > B.length v = Nothing
  | otherwise = do
      let a = B.index v i
          b = B.index v (i + 1)
          d = B.index v (i + 2)
          e = B.index v (i + 3)
          w = fromIntegral :: Word8 -> Word32
      pure $ case en of
        LE -> w a .|. (w b `shiftL` 8) .|. (w d `shiftL` 16) .|. (w e `shiftL` 24)
        BE -> (w a `shiftL` 24) .|. (w b `shiftL` 16) .|. (w d `shiftL` 8) .|. w e

-- ---------------------------------------------------------------- TIFF entry parsing

typeSize :: Word16 -> Maybe Int
typeSize = \case
  1  -> Just 1   -- BYTE
  2  -> Just 1   -- ASCII
  3  -> Just 2   -- SHORT
  4  -> Just 4   -- LONG
  5  -> Just 8   -- RATIONAL
  6  -> Just 1   -- SBYTE
  7  -> Just 1   -- UNDEFINED
  8  -> Just 2   -- SSHORT
  9  -> Just 4   -- SLONG
  10 -> Just 8   -- SRATIONAL
  11 -> Just 4   -- FLOAT
  12 -> Just 8   -- DOUBLE
  13 -> Just 4   -- IFD
  _  -> Nothing

typeName :: Word16 -> String
typeName = \case
  1  -> "BYTE"
  2  -> "ASCII"
  3  -> "SHORT"
  4  -> "LONG"
  5  -> "RATIONAL"
  6  -> "SBYTE"
  7  -> "UNDEFINED"
  8  -> "SSHORT"
  9  -> "SLONG"
  10 -> "SRATIONAL"
  11 -> "FLOAT"
  12 -> "DOUBLE"
  13 -> "IFD"
  t  -> "TYPE" ++ show t

-- | Parse one 12-byte IFD entry. Returns the entry and any issues found.
parseEntry :: Ctx -> Int -> (Entry, [Issue])
parseEntry ctx pos =
  case (u16At ctx pos, u16At ctx (pos + 2), u32At ctx (pos + 4)) of
    (Just tag, Just typ, Just cnt) ->
      case typeSize typ of
        Nothing ->
          ( Entry tag typ cnt pos Nothing False
          , [mkIssue SevErr "TAG-TYPE" (tagW tag) ("unknown TIFF type " ++ show typ)]
          )
        Just sz ->
          let total = toInteger sz * toInteger cnt
          in if total > 1000000000
             then
               ( Entry tag typ cnt pos Nothing False
               , [mkIssue SevErr "TAG-COUNT" (tagW tag)
                    ("implausible value size " ++ show total ++ " bytes (count " ++ show cnt ++ ")")]
               )
             else if total <= 4
               then case bytesAt ctx (pos + 8) (fromIntegral total) of
                      Just v -> (Entry tag typ cnt pos (Just v) False, [])
                      Nothing -> (Entry tag typ cnt pos Nothing False,
                                  [mkIssue SevErr "TAG-TRUNC" (tagW tag) "inline value runs past EOF"])
               else case u32At ctx (pos + 8) of
                      Nothing ->
                        (Entry tag typ cnt pos Nothing True,
                         [mkIssue SevErr "TAG-TRUNC" (tagW tag) "cannot read value offset"])
                      Just vo ->
                        let vi = fromIntegral vo
                            n = fromIntegral total
                        in case bytesAt ctx vi n of
                             Just v ->
                               ( Entry tag typ cnt pos (Just v) True
                               , [ mkIssue SevWarn "TAG-ALIGN" (tagW tag)
                                     ("value offset " ++ show vi ++ " is not word-aligned")
                                 | odd vi ]
                               )
                             Nothing ->
                               ( Entry tag typ cnt pos Nothing True
                               , [mkIssue SevErr "TAG-RANGE" (tagW tag)
                                    ("value range " ++ show vi ++ "+" ++ show n
                                     ++ " exceeds file size " ++ show (fileSize ctx))]
                               )
    _ ->
      (Entry 0 0 0 pos Nothing False,
       [mkIssue SevErr "TAG-TRUNC" ("@0x" ++ showHex pos "") "entry header runs past EOF"])
  where
    tagW t = "0x" ++ showHex t "" ++ " (" ++ tagName t ++ ")"

-- ---------------------------------------------------------------- IFD walk

walkIFD :: Ctx -> String -> Int -> Int -> Acc -> Acc
walkIFD ctx label off depth acc
  | depth > 12 =
      addI acc (mkIssue SevErr "IFD-DEPTH" label ("IFD nesting deeper than 12 at offset " ++ show off))
  | off < 8 =
      addI acc (mkIssue SevErr "IFD-OFFSET" label ("IFD offset " ++ show off ++ " points into the header"))
  | Set.member off (accVisited acc) =
      addI acc (mkIssue SevWarn "IFD-SHARED" label
                 ("IFD offset " ++ show off ++ " already visited (loop or shared sub-IFD)"))
  | otherwise =
      case u16At ctx off of
        Nothing ->
          addI acc (mkIssue SevErr "IFD-TRUNC" label ("IFD at offset " ++ show off ++ " is outside the file"))
        Just n16 ->
          let n = fromIntegral n16 :: Int
              base = off + 2
              endI = toInteger base + toInteger n * 12 + 4
          in if n > 4096
             then addI acc (mkIssue SevErr "IFD-COUNT" label ("implausible IFD entry count " ++ show n))
             else if endI > toInteger (fileSize ctx)
             then addI acc (mkIssue SevErr "IFD-TRUNC" label
                             ("IFD at " ++ show off ++ " with " ++ show n ++ " entries runs past EOF"))
             else
               let positions = [base, base + 12 .. base + (n - 1) * 12]
                   (entries, eIss) = unzip [ parseEntry ctx p | p <- positions ]
                   nextOff = u32At ctx (base + n * 12)
                   acc1 = acc
                     { accVisited = Set.insert off (accVisited acc)
                     , accIfds = accIfds acc ++ [IFD label off entries]
                     , accIssues = reverse (concat eIss) ++ accIssues acc
                     }
                   acc2 = foldl' (\a (lb, o) -> walkIFD ctx lb o (depth + 1) a)
                                 acc1 (subIFDs ctx label entries)
               in case nextOff of
                    Nothing -> addI acc2 (mkIssue SevErr "IFD-NEXT" label "cannot read next-IFD offset")
                    Just 0 -> acc2
                    Just no
                      | fromIntegral no == off ->
                          addI acc2 (mkIssue SevErr "IFD-LOOP" label "next-IFD pointer points to itself")
                      | otherwise -> walkIFD ctx (label ++ "/next") (fromIntegral no) (depth + 1) acc2

addI :: Acc -> Issue -> Acc
addI a i = a { accIssues = i : accIssues a }

subIFDs :: Ctx -> String -> [Entry] -> [(String, Int)]
subIFDs ctx parent es =
  concat
    [ [ (parent ++ "/sub" ++ show i, fromIntegral o)
      | (i, o) <- zip [0 :: Int ..] (take 32 (entryLongs ctx e))
      , o /= 0
      ]
    | Just e <- [findE 0x014A es]
    ]
    ++ [ (parent ++ "/exif", fromIntegral o)
       | Just e <- [findE 0x8769 es], o <- take 1 (entryLongs ctx e), o /= 0 ]
    ++ [ (parent ++ "/gps", fromIntegral o)
       | Just e <- [findE 0x8825 es], o <- take 1 (entryLongs ctx e), o /= 0 ]
    ++ [ (parent ++ "/interop", fromIntegral o)
       | Just e <- [findE 0xA005 es], o <- take 1 (entryLongs ctx e), o /= 0 ]

-- ---------------------------------------------------------------- decoding

entryLongs :: Ctx -> Entry -> [Word32]
entryLongs ctx e = case eValue e of
  Nothing -> []
  Just v ->
    let n = min (fromIntegral (eCount e)) (B.length v `div` 4)
    in [ x | i <- [0 .. n - 1], Just x <- [bsU32 (cEndian ctx) v (4 * i)] ]

entryShorts :: Ctx -> Entry -> [Word16]
entryShorts ctx e = case eValue e of
  Nothing -> []
  Just v ->
    let n = min (fromIntegral (eCount e)) (B.length v `div` 2)
    in [ x | i <- [0 .. n - 1], Just x <- [bsU16 (cEndian ctx) v (2 * i)] ]

entryByteVals :: Entry -> [Word8]
entryByteVals e = maybe [] B.unpack (eValue e)

entryAscii :: Entry -> String
entryAscii e = maybe "" (BC.unpack . BC.takeWhile (/= '\0')) (eValue e)

-- | Numeric values of an entry for any integer-ish TIFF type.
-- RATIONAL/SRATIONAL are reduced to an integer quotient.
entryScalars :: Ctx -> Entry -> [Integer]
entryScalars ctx e = case eValue e of
  Nothing -> []
  Just v ->
    let en = cEndian ctx
        n2 = min (fromIntegral (eCount e)) (B.length v `div` 2) :: Int
        n4 = min (fromIntegral (eCount e)) (B.length v `div` 4) :: Int
        rats = [ (a, b)
               | i <- [0 .. n4 - 1]
               , Just a <- [bsU32 en v (8 * i)]
               , Just b <- [bsU32 en v (8 * i + 4)]
               ]
    in case eType e of
         1 -> map fromIntegral (B.unpack v)
         3 -> map fromIntegral [x | i <- [0 .. n2 - 1], Just x <- [bsU16 en v (2 * i)]]
         4 -> map fromIntegral (entryLongs ctx e)
         6 -> map (fromIntegral . (fromIntegral :: Word8 -> Int8)) (B.unpack v)
         8 -> [ fromIntegral (fromIntegral x :: Int16)
              | i <- [0 .. n2 - 1], Just x <- [bsU16 en v (2 * i)] ]
         9 -> [ fromIntegral (fromIntegral x :: Int32)
              | i <- [0 .. n4 - 1], Just x <- [bsU32 en v (4 * i)] ]
         5 -> [ toInteger a `div` max 1 (toInteger b) | (a, b) <- rats ]
         10 -> [ toInteger (fromIntegral a :: Int32)
                 `div` max 1 (toInteger (fromIntegral b :: Int32))
               | (a, b) <- rats ]
         _ -> []

findE :: Word16 -> [Entry] -> Maybe Entry
findE t = listToMaybe . filter ((== t) . eTag)

hasE :: Word16 -> [Entry] -> Bool
hasE t es = isJust (findE t es)

ifdInts :: Ctx -> IFD -> Word16 -> [Word32]
ifdInts ctx ifd t = maybe [] (entryLongs ctx) (findE t (ifdEntries ifd))

ifdInt :: Ctx -> IFD -> Word16 -> Maybe Word32
ifdInt ctx ifd t = listToMaybe (ifdInts ctx ifd t)

-- ---------------------------------------------------------------- checks

checkFile :: Ctx -> [IFD] -> [Issue]
checkFile ctx ifds =
  concatMap (checkIFD ctx) ifds ++ checkDNG ctx ifds

checkIFD :: Ctx -> IFD -> [Issue]
checkIFD ctx ifd = concat
  [ dupCheck
  , dimsCheck
  , orientationCheck
  , compressionCheck
  , stripTileCheck
  , rawSizeCheck
  , bitsCheck
  , cfaCheck
  , blackCheck
  , activeAreaCheck
  , cropCheck
  , opcodeCheck
  , miscCheck
  ]
  where
    es = ifdEntries ifd
    lbl = ifdLabel ifd
    getI t = findE t es
    nums t = maybe [] (entryScalars ctx) (getI t)
    num t = listToMaybe (nums t)
    issue sev code msg = mkIssue sev code lbl msg

    -- Duplicate tags are a common cause of parser ambiguity.
    dupCheck =
      [ issue SevWarn "TAG-DUP" ("tag 0x" ++ showHex t "" ++ " (" ++ tagName t ++ ") appears "
                                  ++ show n ++ " times")
      | (t, n) <- Map.toList (Map.fromListWith (+) [(eTag e, 1 :: Int) | e <- es])
      , n > 1
      ]

    dimsCheck = case (num 0x0100, num 0x0101) of
      (Nothing, Nothing) -> []
      (Nothing, Just _) -> [issue SevErr "DIM-MISSING" "ImageLength present but ImageWidth missing"]
      (Just _, Nothing) -> [issue SevErr "DIM-MISSING" "ImageWidth present but ImageLength missing"]
      (Just w, Just h)
        | w == 0 || h == 0 -> [issue SevErr "DIM-ZERO" ("image dimensions " ++ show w ++ "x" ++ show h)]
        | w > 200000 || h > 200000 ->
            [issue SevWarn "DIM-LARGE" ("implausible image size " ++ show w ++ "x" ++ show h)]
        | otherwise -> []

    orientationCheck = case num 0x0112 of
      Just o | o < 1 || o > 8 -> [issue SevWarn "ORIENT" ("orientation " ++ show o ++ " outside 1..8")]
      _ -> []

    compressionCheck =
      let c = fromMaybe 1 (num 0x0103) :: Integer
          photo = num 0x0106
          isRaw = photo == Just 32803 || photo == Just 34892
          known = [1, 2, 3, 4, 5, 6, 7, 8, 32773, 34892, 34925, 50000, 50001]
          dngAllowed = [1, 7, 8, 32773, 34892]
      in (if c `notElem` known
            then [issue SevErr "COMPRESSION-UNKNOWN" ("compression " ++ show c ++ " is not a known TIFF/DNG code")]
            else [])
         ++ (if isRaw && c `notElem` dngAllowed
               then [issue SevWarn "COMPRESSION-NONDNG" ("compression " ++ show c ++ " is not allowed for DNG raw data")]
               else [])
         ++ (case c of
               34892 -> [issue SevWarn "APP-LOSSY-JPEG" "lossy JPEG raw (34892): app pipeline expects lossless input"]
               8     -> [issue SevWarn "APP-DEFLATE" "Deflate-compressed raw (8): verify app parser support"]
               7     -> [issue SevInfo "APP-LJPEG" "lossless JPEG raw (7): supported by LosslessJpeg decoder"]
               _     -> [])

    stripTileCheck =
      let so = nums 0x0111
          sc = nums 0x0117
          to_ = nums 0x0144
          tc = nums 0x0145
          comp = fromMaybe 1 (num 0x0103) :: Integer
          lenEq name a b = [ issue SevErr "STRIP-LEN" (name ++ " offsets/byte-counts length mismatch: "
                                                       ++ show (length a) ++ " vs " ++ show (length b))
                           | length a /= length b ]
          ranges name offs cnts =
            [ issue SevErr "STRIP-RANGE" (name ++ " " ++ show i ++ ": offset " ++ show o
                                          ++ " + " ++ show n ++ " exceeds file size")
            | (i, (o, n)) <- zip [0 :: Int ..] (zip offs cnts)
            , toInteger o + toInteger n > toInteger (fileSize ctx) ]
            ++ [ issue SevErr "STRIP-ZERO" (name ++ " " ++ show i ++ " has zero byte count")
               | (i, n) <- zip [0 :: Int ..] cnts, n == 0 ]
      in if null so && null sc && null to_ && null tc then []
         else lenEq "strip" so sc ++ ranges "strip" so sc
              ++ lenEq "tile" to_ tc ++ ranges "tile" to_ tc
              -- The LosslessJpeg path decodes tiles as well as strips; only
              -- other compressions make the app reject a tiled raw image.
              ++ (if not (null to_) || not (null tc)
                    then [issue SevWarn "APP-TILED"
                           ("tiled raw (compression " ++ show comp ++ "): app parser handles tiles only for lossless JPEG")
                         | comp /= 7]
                    else [])

    rawSizeCheck =
      let c = fromMaybe 1 (num 0x0103) :: Integer
          photo = num 0x0106
          isRaw = photo == Just 32803 || photo == Just 34892
          tiled = hasE 0x0144 es
          w = num 0x0100
          h = num 0x0101
          spp = fromMaybe 1 (num 0x0115)
          bits = fromMaybe 8 (num 0x0102)
          cnts = nums 0x0117
          total = sum cnts
      in if not isRaw || tiled || c /= 1 || bits `mod` 8 /= 0 then []
         else case (w, h) of
                (Just ww, Just hh) ->
                  let expected = ww * hh * spp * (bits `div` 8)
                      tol = max 64 (expected `div` 100)
                  in if abs (total - expected) > tol
                     then [issue SevWarn "SIZE-MISMATCH"
                            ("strip bytes " ++ show total ++ ", expected about " ++ show expected
                             ++ " for " ++ show ww ++ "x" ++ show hh ++ " x " ++ show spp
                             ++ " x " ++ show bits ++ "-bit")]
                     else []
                _ -> []

    bitsCheck = case num 0x0102 of
      Nothing -> []
      Just b
        | b == 0 || b > 32 -> [issue SevErr "BITS-RANGE" ("BitsPerSample " ++ show b)]
        | b == 12 && fromMaybe 1 (num 0x0103) == 1 ->
            [issue SevWarn "APP-PACKED12" "12-bit packed samples: app parser does not support packed 12-bit (audit)"]
        | b `notElem` [8, 10, 12, 14, 16] -> [issue SevInfo "BITS-UNUSUAL" ("BitsPerSample " ++ show b)]
        | otherwise -> []

    cfaCheck
      | num 0x0106 == Just 32803 =
          (if not (hasE 0x828D es) then [issue SevErr "CFA-REPEAT" "CFA image without CFARepeatPatternDim (0x828D)"] else [])
          ++ (if not (hasE 0x828E es) then [issue SevErr "CFA-PATTERN" "CFA image without CFAPattern (0x828E)"] else [])
          ++ [ issue SevErr "CFA-SPP" ("CFA image with SamplesPerPixel " ++ show s)
             | Just s <- [num 0x0115], s /= 1 ]
      | otherwise = []

    blackCheck =
      case getI 0xC61A of
        Nothing -> []
        Just e ->
          let cnt = fromIntegral (eCount e) :: Int
              spp = fromIntegral (fromMaybe 1 (num 0x0115)) :: Int
              repDims = map fromIntegral (nums 0xC619) :: [Int]
              repProd = product repDims
              ok = cnt == 1 || cnt == spp || (repProd > 1 && cnt == repProd)
          in [ issue SevWarn "BLACKLEVEL-COUNT"
                ("BlackLevel count " ++ show cnt ++ ", expected 1, SamplesPerPixel (" ++ show spp
                 ++ ") or BlackLevelRepeatDim product (" ++ show repProd ++ ")")
             | not ok ]
             ++ case (listToMaybe (entryScalars ctx e), num 0xC61D) of
                  (Just bl, Just wl) | bl >= wl ->
                    [issue SevWarn "LEVELS" ("BlackLevel " ++ show bl ++ " >= WhiteLevel " ++ show wl)]
                  _ -> []

    activeAreaCheck =
      case nums 0xC68D of
        [top, left, bottom, right] ->
          let (hh, ww) = (fromMaybe 0 (num 0x0101), fromMaybe 0 (num 0x0100))
          in [ issue SevWarn "ACTIVE-AREA"
                ("ActiveArea [" ++ intercalate "," (map show [top, left, bottom, right])
                 ++ "] outside image " ++ show ww ++ "x" ++ show hh)
             | left >= right || top >= bottom || right > ww || bottom > hh ]
        [] -> []
        xs -> [issue SevWarn "ACTIVE-AREA" ("ActiveArea has " ++ show (length xs) ++ " values, expected 4")]

    cropCheck =
      case (nums 0xC61F, nums 0xC620) of
        ([ox, oy], [cw, ch]) ->
          let (hh, ww) = (fromMaybe 0 (num 0x0101), fromMaybe 0 (num 0x0100))
          in [ issue SevWarn "CROP-RANGE"
                ("DefaultCrop " ++ show cw ++ "x" ++ show ch ++ " at " ++ show ox ++ "," ++ show oy
                 ++ " exceeds image " ++ show ww ++ "x" ++ show hh)
             | ox + cw > ww || oy + ch > hh || cw == 0 || ch == 0 ]
        ([], []) -> []
        (a, b) -> [issue SevWarn "CROP-PARTIAL"
                    ("DefaultCropOrigin " ++ show (length a) ++ " value(s), DefaultCropSize "
                     ++ show (length b) ++ " value(s), expected 2 and 2")]

    opcodeCheck = concat
      [ case parseOpcodeList v of
          Left err -> [issue SevErr "OPCODE-STRUCT" (tagName t ++ ": " ++ err)]
          Right ops -> [ issue SevInfo "OPCODE"
                           (tagName t ++ ": " ++ show (length ops) ++ " opcode(s), ids "
                            ++ intercalate "," (map (show . (\(a,_,_,_) -> a)) ops))
                       | not (null ops) ]
                       ++ [ issue SevWarn "OPCODE-UNKNOWN" (tagName t ++ ": unknown opcode id " ++ show oid)
                          | (oid, _, _, _) <- ops, oid `notElem` knownOpcodeIds ]
      | t <- [0xC740, 0xC741, 0xC74E]
      , Just e <- [getI t]
      , Just v <- [eValue e]
      ]

    miscCheck =
      [ issue SevInfo "APP-ROWINTERLEAVE" "RowInterleaveFactor present: app parser does not handle row interleave"
      | hasE 0xC71F es ]
      ++ [ issue SevInfo "APP-SUBTILE" "SubTileBlockSize present: app parser does not handle sub-tiles"
         | hasE 0xC71E es ]

knownOpcodeIds :: [Word32]
knownOpcodeIds = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10]

-- | DNG opcode lists are always big-endian, whatever the byte order of the
-- TIFF file, so they can be copied between files without being understood
-- (DNG 1.4 spec, "Opcode Lists"). Reading them with the file order turns a
-- count of 4 into 0x04000000 and rejects valid files.
parseOpcodeList :: B.ByteString -> Either String [(Word32, Word32, Word32, Word32)]
parseOpcodeList v = do
  cnt <- maybe (Left "cannot read opcode count") Right (bsU32 BE v 0)
  let n = fromIntegral cnt :: Int
  when (n > 10000) (Left ("implausible opcode count " ++ show n))
  go 4 n []
  where
    go _ 0 acc = Right (reverse acc)
    go off k acc = do
      let need = toInteger off + 16
      when (need > toInteger (B.length v)) (Left ("opcode header at " ++ show off ++ " runs past value"))
      oid <- maybe (Left "cannot read opcode id") Right (bsU32 BE v off)
      ver <- maybe (Left "cannot read opcode version") Right (bsU32 BE v (off + 4))
      fl  <- maybe (Left "cannot read opcode flags") Right (bsU32 BE v (off + 8))
      sz  <- maybe (Left "cannot read opcode size") Right (bsU32 BE v (off + 12))
      let pstart = toInteger (off + 16)
          pend = pstart + toInteger sz
      when (pend > toInteger (B.length v))
        (Left ("opcode " ++ show oid ++ " params run past value"))
      go (off + 16 + fromIntegral sz) (k - 1) ((oid, ver, fl, sz) : acc)

-- Whole-file DNG checks.
checkDNG :: Ctx -> [IFD] -> [Issue]
checkDNG ctx ifds
  | null dngIfds = []
  | otherwise =
      [ issue SevWarn "DNG-VERSION-IFD0" "DNGVersion is not in IFD0"
      | not (hasE 0xC612 (ifdEntries ifd0)) ]
      ++ versionCheck
      ++ requiredChecks
  where
    ifd0 = fromMaybe (IFD "IFD0" 0 []) (listToMaybe ifds)
    allEs = concatMap ifdEntries ifds
    dngIfds = [i | i <- ifds, hasE 0xC612 (ifdEntries i)]
    issue sev code msg = mkIssue sev code (ifdLabel ifd0) msg

    versionCheck = case findE 0xC612 (ifdEntries ifd0) of
      Nothing -> []
      Just e ->
        let b = entryByteVals e
        in [ issue SevErr "DNGVERSION-COUNT" ("DNGVersion count " ++ show (length b) ++ ", expected 4")
           | length b /= 4 ]
           ++ [ issue SevWarn "DNGVERSION-MAJOR" ("DNG major version " ++ show (head b) ++ ", parser targets 1.x")
              | not (null b), head b /= 1 ]

    requiredChecks =
      [ issue SevErr "MODEL-MISSING" "UniqueCameraModel (0xC614) is missing: app cannot name the camera"
      | not (hasE 0xC614 allEs) ]
      ++ [ issue SevWarn "CM-MISSING" "no ColorMatrix1/ColorMatrix2: app color pipeline may fall back"
         | not (hasE 0xC621 allEs) && not (hasE 0xC622 allEs) ]
      ++ [ issue SevWarn "WB-MISSING" "no AsShotNeutral/AsShotWhiteXY: white balance cannot be derived"
         | not (hasE 0xC628 allEs) && not (hasE 0xC629 allEs) ]
      ++ [ issue SevWarn "ILLUM-MISSING" "ColorMatrix1 present without CalibrationIlluminant1"
         | hasE 0xC621 allEs && not (hasE 0xC65A allEs) ]
      ++ [ issue SevInfo "MODEL-NONUL" "UniqueCameraModel is not NUL-terminated"
         | Just e <- [findE 0xC614 allEs]
         , let b = entryByteVals e
         , not (null b), last b /= 0 ]

-- ---------------------------------------------------------------- rendering

renderHuman :: FilePath -> Ctx -> [IFD] -> [Issue] -> String
renderHuman path ctx ifds iss =
  unlines $
    [ "dng-check " ++ version ++ "  " ++ path
    , "  size " ++ show (fileSize ctx) ++ " bytes, byte order " ++ show (cEndian ctx)
      ++ ", IFDs " ++ show (length ifds)
    ]
    ++ [ "    " ++ ifdLabel i ++ " @" ++ show (ifdOffset i) ++ ": " ++ show (length (ifdEntries i)) ++ " entries"
       | i <- ifds ]
    ++ (if null iss
          then ["  issues: none"]
          else ["  issues:"] ++
               [ "    [" ++ sevS (iSev i) ++ "] " ++ iCode i ++ " " ++ iWhere i ++ ": " ++ iMsg i
               | i <- iss ])
    ++ [ "  result: " ++ show nErr ++ " error(s), " ++ show nWarn ++ " warning(s), "
         ++ show nInfo ++ " info" ]
  where
    nErr  = length [() | i <- iss, iSev i == SevErr]
    nWarn = length [() | i <- iss, iSev i == SevWarn]
    nInfo = length [() | i <- iss, iSev i == SevInfo]

renderJson :: FilePath -> Ctx -> [IFD] -> [Issue] -> String
renderJson path ctx ifds iss =
  "{" ++ intercalate ","
    [ kv "tool" (jsonStr "dng-check")
    , kv "version" (jsonStr version)
    , kv "file" (jsonStr path)
    , kv "size" (show (fileSize ctx))
    , kv "byteOrder" (jsonStr (show (cEndian ctx)))
    , kv "ifds" ("[" ++ intercalate "," (map ifdJson ifds) ++ "]")
    , kv "issues" ("[" ++ intercalate "," (map issueJson iss) ++ "]")
    , kv "summary" ("{" ++ intercalate ","
        [ kv "errors" (show (length [() | i <- iss, iSev i == SevErr]))
        , kv "warnings" (show (length [() | i <- iss, iSev i == SevWarn]))
        , kv "infos" (show (length [() | i <- iss, iSev i == SevInfo]))
        ] ++ "}")
    ] ++ "}"
  where
    kv k v = jsonStr k ++ ":" ++ v
    ifdJson i = "{" ++ intercalate ","
      [ kv "label" (jsonStr (ifdLabel i))
      , kv "offset" (show (ifdOffset i))
      , kv "entries" (show (length (ifdEntries i)))
      ] ++ "}"
    issueJson i = "{" ++ intercalate ","
      [ kv "severity" (jsonStr (toLowerAscii (sevS (iSev i))))
      , kv "code" (jsonStr (iCode i))
      , kv "where" (jsonStr (iWhere i))
      , kv "message" (jsonStr (iMsg i))
      ] ++ "}"

hexTag :: Word16 -> String
hexTag t =
  let h = map toUpper (showHex t "")
  in "0x" ++ replicate (4 - length h) '0' ++ h

toLowerAscii :: String -> String
toLowerAscii = map (\c -> if c >= 'A' && c <= 'Z' then toEnum (ord c + 32) else c)

jsonStr :: String -> String
jsonStr s = '"' : concatMap esc s ++ "\""
  where
    esc '"'  = "\\\""
    esc '\\' = "\\\\"
    esc '\n' = "\\n"
    esc '\r' = "\\r"
    esc '\t' = "\\t"
    esc c
      | ord c < 0x20 = "\\u" ++ pad4 (showHex (ord c) "")
      | otherwise = [c]
    pad4 h = replicate (4 - length h) '0' ++ h

renderSummary :: Ctx -> [IFD] -> String
renderSummary ctx ifds = concat
  [ ifdLabel i ++ " @" ++ show (ifdOffset i) ++ "\n"
    ++ intercalate "\n" [ "  " ++ tagLine e | e <- sortOn eTag (ifdEntries i) ]
    ++ "\n"
  | i <- ifds ]
  where
    tagLine e =
      let nm = hexTag (eTag e) ++ " " ++ tagName (eTag e)
          ty = typeName (eType e) ++ "[" ++ show (eCount e) ++ "]"
          val = case eValue e of
                  Nothing -> "<unreadable>"
                  Just v -> renderValue ctx (eType e) v
      in nm ++ " " ++ ty ++ " = " ++ val

renderValue :: Ctx -> Word16 -> B.ByteString -> String
renderValue ctx typ v
  | typ == 2 = jsonStr (take 64 (BC.unpack (BC.takeWhile (/= '\0') v)))
  | typ `elem` [1, 6, 7] = capList (map show (B.unpack v))
  | typ == 3 = capList (map show (shorts))
  | typ == 8 = capList (map show (map signed16 (shorts)))
  | typ == 4 = capList (map show (entryLongs ctx (Entry 0 typ (fromIntegral (B.length v `div` 4)) 0 (Just v) True)))
  | typ == 9 = capList (map show (map signed32 (entryLongs ctx (Entry 0 typ (fromIntegral (B.length v `div` 4)) 0 (Just v) True))))
  | typ == 5 = capList (map rat (pairs))
  | typ == 10 = capList (map srat (pairs))
  | typ == 11 = capList (map (show . castWord32ToFloat) (entryLongs ctx (Entry 0 4 (fromIntegral (B.length v `div` 4)) 0 (Just v) True)))
  | typ == 12 = "<double>"
  | otherwise = "<" ++ show (B.length v) ++ " bytes>"
  where
    shorts = [x | i <- [0 .. B.length v `div` 2 - 1], Just x <- [bsU16 (cEndian ctx) v (2 * i)]]
    signed16 x = fromIntegral (fromIntegral x :: Int16)
    signed32 x = fromIntegral (fromIntegral x :: Int32)
    pairs = [(a, b) | i <- [0 .. B.length v `div` 8 - 1]
                    , Just a <- [bsU32 (cEndian ctx) v (8 * i)]
                    , Just b <- [bsU32 (cEndian ctx) v (8 * i + 4)]]
    rat (a, b) = show a ++ "/" ++ show b
    srat (a, b) = show (fromIntegral a :: Int32) ++ "/" ++ show (fromIntegral b :: Int32)
    capList xs = intercalate "," (take 16 xs) ++ (if length xs > 16 then ",..." else "")

-- ---------------------------------------------------------------- header + driver

parseHeader :: B.ByteString -> Either [Issue] (Endian, Int)
parseHeader bs
  | B.length bs < 8 = Left [mkIssue SevErr "HEADER-TRUNC" "file" "shorter than 8 bytes"]
  | otherwise =
      let b0 = B.index bs 0
          b1 = B.index bs 1
          en = if b0 == 0x49 && b1 == 0x49 then Just LE
               else if b0 == 0x4D && b1 == 0x4D then Just BE
               else Nothing
      in case en of
           Nothing -> Left [mkIssue SevErr "HEADER-ORDER" "file" "bad byte-order mark (expected II or MM)"]
           Just e ->
             let ctx = Ctx bs e
             in case u16At ctx 2 of
                  Just 42 ->
                    case u32At ctx 4 of
                      Just 0 -> Left [mkIssue SevErr "HEADER-IFD0" "file" "IFD0 offset is 0"]
                      Just o -> Right (e, fromIntegral o)
                      Nothing -> Left [mkIssue SevErr "HEADER-TRUNC" "file" "cannot read IFD0 offset"]
                  Just 43 -> Left [mkIssue SevErr "BIGTIFF" "file" "BigTIFF is not supported by this checker"]
                  Just m -> Left [mkIssue SevErr "HEADER-MAGIC" "file" ("bad TIFF magic " ++ show m)]
                  Nothing -> Left [mkIssue SevErr "HEADER-TRUNC" "file" "cannot read TIFF magic"]

checkBytes :: FilePath -> B.ByteString -> (Maybe Ctx, [IFD], [Issue])
checkBytes _ bs =
  case parseHeader bs of
    Left iss -> (Nothing, [], iss)
    Right (en, ifd0) ->
      let ctx = Ctx bs en
          acc0 = Acc [] [] Set.empty
          acc = walkIFD ctx "IFD0" ifd0 0 acc0
          iss = nub (accIssues acc ++ checkFile ctx (accIfds acc))
      in (Just ctx, accIfds acc, sortIssues iss)

sortIssues :: [Issue] -> [Issue]
sortIssues = sortOn (\i -> (sevRank (iSev i), iCode i, iWhere i))

data Opts = Opts { oJson :: Bool, oSummary :: Bool, oStrict :: Bool }

defaultOpts :: Opts
defaultOpts = Opts False False False

parseArgs :: [String] -> (Opts, [String])
parseArgs = go defaultOpts
  where
    go o [] = (o, [])
    go o (a:as) = case a of
      "--json"    -> go o { oJson = True } as
      "--summary" -> go o { oSummary = True } as
      "--strict"  -> go o { oStrict = True } as
      _ | take 1 a == "-" -> go o as  -- unknown flags ignored, files must not start with '-'
        | otherwise -> let (o', fs) = go o as in (o', a : fs)

usage :: String
usage = unlines
  [ "dng-check " ++ version ++ " - structural / DNG conformance checker"
  , ""
  , "usage: dng-check [--json] [--summary] [--strict] FILE..."
  , ""
  , "  --json     machine-readable report (one JSON object per file)"
  , "  --summary  dump IFD tags (diffable against parser dumps)"
  , "  --strict   exit 1 if any warnings were found"
  , ""
  , "exit: 0 clean, 1 warnings with --strict, 2 structural errors or unreadable file"
  ]

main :: IO ()
main = do
  as <- getArgs
  if null as || any (`elem` ["-h", "--help"]) as
    then putStr usage
    else do
      let (opts, files) = parseArgs as
      if null files
        then putStr usage
        else do
          codes <- mapM (runOne opts) files
          exitWith (toExit (maximum (0 : codes)))
  where
    toExit 2 = ExitFailure 2
    toExit 1 = ExitFailure 1
    toExit _ = ExitSuccess

runOne :: Opts -> FilePath -> IO Int
runOne opts path = do
  exists <- doesFileExist path
  if not exists
    then do
      hPutStrLn stderr ("dng-check: " ++ path ++ ": no such file")
      pure 2
    else do
      bs <- B.readFile path
      let (mctx, ifds, iss) = checkBytes path bs
      case mctx of
        Nothing -> do
          putStr (if oJson opts then renderJson path (Ctx bs LE) [] iss else renderHuman path (Ctx bs LE) [] iss)
          pure 2
        Just ctx -> do
          if oSummary opts
            then putStr (renderSummary ctx ifds)
            else if oJson opts
              then putStrLn (renderJson path ctx ifds iss)
              else putStr (renderHuman path ctx ifds iss)
          let nErr = length [() | i <- iss, iSev i == SevErr]
              nWarn = length [() | i <- iss, iSev i == SevWarn]
          pure $ if nErr > 0 then 2
                 else if oStrict opts && nWarn > 0 then 1
                 else 0

-- ---------------------------------------------------------------- tag names

tagName :: Word16 -> String
tagName t = fromMaybe ("TAG" ++ show t) (Map.lookup t tagNames)

tagNames :: Map.Map Word16 String
tagNames = Map.fromList
  [ (0x00FE, "NewSubfileType"), (0x00FF, "SubfileType")
  , (0x0100, "ImageWidth"), (0x0101, "ImageLength")
  , (0x0102, "BitsPerSample"), (0x0103, "Compression")
  , (0x0106, "PhotometricInterpretation")
  , (0x010E, "ImageDescription")
  , (0x0111, "StripOffsets"), (0x0112, "Orientation")
  , (0x0115, "SamplesPerPixel"), (0x0116, "RowsPerStrip")
  , (0x0117, "StripByteCounts"), (0x011A, "XResolution")
  , (0x011B, "YResolution"), (0x011C, "PlanarConfiguration")
  , (0x0128, "ResolutionUnit")
  , (0x0131, "Software"), (0x0132, "DateTime")
  , (0x013B, "Artist"), (0x0144, "TileOffsets")
  , (0x0145, "TileByteCounts"), (0x014A, "SubIFDs")
  , (0x0153, "SampleFormat")
  , (0x828D, "CFARepeatPatternDim"), (0x828E, "CFAPattern")
  , (0x8298, "Copyright"), (0x829A, "ExposureTime")
  , (0x829D, "FNumber"), (0x8769, "ExifIFD")
  , (0x8825, "GPSIFD"), (0x8827, "ISOSpeedRatings")
  , (0x9003, "DateTimeOriginal"), (0x920A, "FocalLength")
  , (0xA005, "InteropIFD"), (0xA434, "LensModel")
  , (0xC612, "DNGVersion"), (0xC613, "DNGBackwardVersion")
  , (0xC614, "UniqueCameraModel"), (0xC615, "LocalizedCameraModel")
  , (0xC616, "CFAPlaneColor"), (0xC617, "CFALayout")
  , (0xC618, "LinearizationTable"), (0xC619, "BlackLevelRepeatDim")
  , (0xC61A, "BlackLevel"), (0xC61B, "BlackLevelDeltaH")
  , (0xC61C, "BlackLevelDeltaV"), (0xC61D, "WhiteLevel")
  , (0xC61E, "DefaultScale"), (0xC61F, "DefaultCropOrigin")
  , (0xC620, "DefaultCropSize"), (0xC621, "ColorMatrix1")
  , (0xC622, "ColorMatrix2"), (0xC623, "CameraCalibration1")
  , (0xC624, "CameraCalibration2"), (0xC625, "ReductionMatrix1")
  , (0xC626, "ReductionMatrix2"), (0xC627, "AnalogBalance")
  , (0xC628, "AsShotNeutral"), (0xC629, "AsShotWhiteXY")
  , (0xC62A, "BaselineExposure"), (0xC62B, "BaselineNoise")
  , (0xC62C, "BaselineSharpness"), (0xC62D, "BayerGreenSplit")
  , (0xC62E, "LinearResponseLimit"), (0xC62F, "CameraSerialNumber")
  , (0xC630, "LensInfo"), (0xC631, "ChromaBlurRadius")
  , (0xC632, "AntiAliasStrength"), (0xC633, "ShadowScale")
  , (0xC634, "DNGPrivateData"), (0xC635, "MakerNoteSafety")
  , (0xC65A, "CalibrationIlluminant1"), (0xC65B, "CalibrationIlluminant2")
  , (0xC65D, "RawDataUniqueID"), (0xC68B, "OriginalRawFileName")
  , (0xC68C, "OriginalRawFileData"), (0xC68D, "ActiveArea")
  , (0xC68E, "MaskedAreas"), (0xC68F, "AsShotICCProfile")
  , (0xC690, "AsShotPreProfileMatrix"), (0xC691, "CurrentICCProfile")
  , (0xC692, "CurrentPreProfileMatrix"), (0xC6BF, "ColorimetricReference")
  , (0xC6F3, "CameraCalibrationSignature"), (0xC6F4, "ProfileCalibrationSignature")
  , (0xC6F5, "ExtraCameraProfiles"), (0xC6F6, "AsShotProfileName")
  , (0xC6F7, "NoiseReductionApplied"), (0xC6F8, "ProfileName")
  , (0xC6F9, "ProfileHueSatMapDims"), (0xC6FA, "ProfileHueSatMapData1")
  , (0xC6FB, "ProfileHueSatMapData2"), (0xC6FC, "ProfileToneCurve")
  , (0xC6FD, "ProfileEmbedPolicy"), (0xC6FE, "ProfileCopyright")
  , (0xC714, "ForwardMatrix1"), (0xC715, "ForwardMatrix2")
  , (0xC716, "PreviewApplicationName"), (0xC717, "PreviewApplicationVersion")
  , (0xC718, "PreviewSettingsName"), (0xC719, "PreviewSettingsDigest")
  , (0xC71A, "PreviewColorSpace"), (0xC71B, "PreviewDateTime")
  , (0xC71C, "RawImageDigest"), (0xC71D, "OriginalRawFileDigest")
  , (0xC71E, "SubTileBlockSize"), (0xC71F, "RowInterleaveFactor")
  , (0xC725, "ProfileLookTableDims"), (0xC726, "ProfileLookTableData")
  , (0xC740, "OpcodeList1"), (0xC741, "OpcodeList2")
  , (0xC74E, "OpcodeList3"), (0xC761, "NoiseProfile")
  , (0xC763, "TimeCodes"), (0xC764, "FrameRate")
  , (0xC772, "TStop"), (0xC789, "ReelName")
  , (0xC7A1, "CameraLabel"), (0xC7A3, "ProfileHueSatMapEncoding")
  , (0xC7A4, "ProfileLookTableEncoding"), (0xC7A5, "BaselineExposureOffset")
  , (0xC7A6, "DefaultBlackRender"), (0xC7A7, "NewRawImageDigest")
  , (0xC7A8, "RawToPreviewGain"), (0xC7B5, "DefaultUserCrop")
  ]
